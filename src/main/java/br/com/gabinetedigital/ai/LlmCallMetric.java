package br.com.gabinetedigital.ai;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;

@Entity
@Table(name="llm_call_metrics",uniqueConstraints=@UniqueConstraint(name="uq_llm_call_request_index",columnNames={"request_id","call_index"}))
public class LlmCallMetric {
    @Id public UUID id;
    @Column(name="request_id",nullable=false) public UUID requestId;
    @Column(name="call_index",nullable=false) public int callIndex;
    @Column(name="period_start",nullable=false) public LocalDate periodStart;
    @Column(nullable=false,length=40) public String provider;
    @Column(nullable=false,length=120) public String model;
    @Column(nullable=false,length=12) public String effort;
    @Column(nullable=false,length=20) public String status;
    @Column(name="started_at",nullable=false) public Instant startedAt;
    @Column(name="finished_at") public Instant finishedAt;
    @Column(name="duration_ms") public Long durationMs;
    @Column(name="input_tokens") public Long inputTokens;
    @Column(name="output_tokens") public Long outputTokens;
    @Column(name="reasoning_tokens") public Long reasoningTokens;
    @Column(name="reserved_cost_usd",nullable=false,precision=18,scale=10) public BigDecimal reservedCostUsd;
    @Column(name="estimated_cost_usd",precision=18,scale=10) public BigDecimal estimatedCostUsd;
    protected LlmCallMetric() {}
}
