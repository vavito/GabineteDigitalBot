package br.com.gabinetedigital.ai;

import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.UUID;

public record AiUsageReport(LocalDate periodStartUtc,boolean budgetEnabled,BigDecimal monthlyBudgetUsd,
                           BigDecimal estimatedSpentUsd,BigDecimal reservedUsd,long calls,long completedCalls,
                           long failedCalls,long inputTokens,long outputTokens,List<Call> recentCalls) {
    public record Call(UUID requestId,int callIndex,String provider,String model,String effort,String status,
                       Instant startedAt,Instant finishedAt,Long durationMs,Long inputTokens,Long outputTokens,
                       Long reasoningTokens,BigDecimal estimatedCostUsd,BigDecimal reservedCostUsd) {}
}
