package br.com.gabinetedigital.ai;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name="llm_usage_budget_state")
public class LlmBudgetState {
    @Id public Integer id;
    @Column(name="period_start",nullable=false) public LocalDate periodStart;
    @Column(name="spent_usd",nullable=false,precision=18,scale=10) public BigDecimal spentUsd;
    @Column(name="reserved_usd",nullable=false,precision=18,scale=10) public BigDecimal reservedUsd;
    protected LlmBudgetState() {}
}
