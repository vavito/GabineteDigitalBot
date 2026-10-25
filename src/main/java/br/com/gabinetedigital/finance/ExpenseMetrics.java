package br.com.gabinetedigital.finance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record ExpenseMetrics(LocalDate from, LocalDate through, UUID businessId, long count,
                             BigDecimal total, BigDecimal average,
                             List<ExpenseMetricGroup> byBusiness, List<ExpenseMetricGroup> byCategory) {
    public ExpenseMetrics {
        byBusiness = List.copyOf(byBusiness);
        byCategory = List.copyOf(byCategory);
    }
}
