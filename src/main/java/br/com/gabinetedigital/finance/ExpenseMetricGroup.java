package br.com.gabinetedigital.finance;

import java.math.BigDecimal;

public record ExpenseMetricGroup(String label, long count, BigDecimal total) {}
