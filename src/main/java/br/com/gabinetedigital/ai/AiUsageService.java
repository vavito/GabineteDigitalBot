package br.com.gabinetedigital.ai;

import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AiUsageService {
    private static final BigDecimal MILLION=new BigDecimal("1000000");
    private static final int COST_SCALE=10;
    private final LlmBudgetRepository budgets;
    private final LlmCallMetricRepository metrics;
    private final AiCostProperties costProperties;

    public record CallReservation(UUID id,BigDecimal reservedCostUsd) {}

    public AiUsageService(LlmBudgetRepository budgets,LlmCallMetricRepository metrics,
                          AiCostProperties costProperties) {
        this.budgets=budgets; this.metrics=metrics; this.costProperties=costProperties;
    }

    @Transactional
    public CallReservation beginCall(UUID requestId,int callIndex,String provider,String model,String effort,
                                    long estimatedInputTokens,int maxOutputTokens) {
        var state=lockedCurrentBudget();
        var period=state.periodStart;
        var reserve=provider.equals("openai")
            ? estimateCost(estimatedInputTokens,maxOutputTokens) : BigDecimal.ZERO.setScale(COST_SCALE);
        var budget=costProperties.monthlyBudgetUsd();
        if (budget.signum()>0 && state.spentUsd.add(state.reservedUsd).add(reserve).compareTo(budget)>0)
            throw new MonthlyAiBudgetExceededException();

        var id=UUID.nameUUIDFromBytes((requestId+":llm-call:"+callIndex).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var metric=new LlmCallMetric();
        metric.id=id; metric.requestId=requestId; metric.callIndex=callIndex; metric.periodStart=period;
        metric.provider=provider; metric.model=model; metric.effort=effort; metric.status="STARTED";
        metric.startedAt=Instant.now(); metric.reservedCostUsd=reserve;
        metrics.saveAndFlush(metric);
        state.reservedUsd=state.reservedUsd.add(reserve);
        budgets.saveAndFlush(state);
        return new CallReservation(id,reserve);
    }

    @Transactional
    public BigDecimal completeCall(UUID metricId,LlmGateway.Usage usage,long durationMs) {
        var metric=metrics.findLocked(metricId).orElseThrow();
        if (!metric.status.equals("STARTED")) return Optional.ofNullable(metric.estimatedCostUsd).orElse(BigDecimal.ZERO);
        var state=lockedCurrentBudget();
        var cost=metric.provider.equals("openai")
            ? estimateCost(usage.inputTokens(),usage.outputTokens()) : BigDecimal.ZERO.setScale(COST_SCALE);
        if (metric.periodStart.equals(state.periodStart)) {
            state.reservedUsd=state.reservedUsd.subtract(metric.reservedCostUsd).max(BigDecimal.ZERO);
            state.spentUsd=state.spentUsd.add(cost);
            budgets.saveAndFlush(state);
        }
        metric.status="COMPLETED"; metric.finishedAt=Instant.now(); metric.durationMs=Math.max(0,durationMs);
        metric.inputTokens=usage.inputTokens(); metric.outputTokens=usage.outputTokens();
        metric.reasoningTokens=usage.reasoningTokens(); metric.estimatedCostUsd=cost;
        metrics.saveAndFlush(metric);
        return cost;
    }

    /** Unknown provider usage keeps its reservation for the rest of the month, failing closed. */
    @Transactional
    public void failedCall(UUID metricId,long durationMs) {
        metrics.findLocked(metricId).ifPresent(metric -> {
            if (!metric.status.equals("STARTED")) return;
            metric.status="FAILED"; metric.finishedAt=Instant.now(); metric.durationMs=Math.max(0,durationMs);
            metrics.saveAndFlush(metric);
        });
    }

    @Transactional
    public AiUsageReport snapshot() {
        var state=lockedCurrentBudget();
        var recent=metrics.findTop50ByPeriodStartOrderByStartedAtDesc(state.periodStart).stream()
            .map(m->new AiUsageReport.Call(m.requestId,m.callIndex,m.provider,m.model,m.effort,m.status,m.startedAt,
                m.finishedAt,m.durationMs,m.inputTokens,m.outputTokens,m.reasoningTokens,m.estimatedCostUsd,m.reservedCostUsd))
            .toList();
        return new AiUsageReport(state.periodStart,costProperties.monthlyBudgetUsd().signum()>0,
            costProperties.monthlyBudgetUsd(),state.spentUsd,state.reservedUsd,
            metrics.countByPeriodStart(state.periodStart),metrics.countByPeriodStartAndStatus(state.periodStart,"COMPLETED"),
            metrics.countByPeriodStartAndStatus(state.periodStart,"FAILED"),
            Optional.ofNullable(metrics.sumInputTokens(state.periodStart)).orElse(0L),
            Optional.ofNullable(metrics.sumOutputTokens(state.periodStart)).orElse(0L),recent);
    }

    private LlmBudgetState lockedCurrentBudget() {
        var state=budgets.findLocked().orElseThrow(()->new IllegalStateException("Estado do orcamento de IA nao inicializado."));
        var current=YearMonth.now(ZoneOffset.UTC).atDay(1);
        if (!state.periodStart.equals(current)) {
            state.periodStart=current; state.spentUsd=BigDecimal.ZERO.setScale(COST_SCALE);
            state.reservedUsd=BigDecimal.ZERO.setScale(COST_SCALE);
            budgets.saveAndFlush(state);
        }
        return state;
    }

    private BigDecimal estimateCost(long inputTokens,long outputTokens) {
        return BigDecimal.valueOf(inputTokens).multiply(costProperties.inputUsdPerMillionTokens())
            .add(BigDecimal.valueOf(outputTokens).multiply(costProperties.outputUsdPerMillionTokens()))
            .divide(MILLION,COST_SCALE,RoundingMode.HALF_UP);
    }
}
