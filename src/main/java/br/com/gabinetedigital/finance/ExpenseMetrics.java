package br.com.gabinetedigital.finance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record ExpenseMetrics(LocalDate from, LocalDate through, UUID businessId,
                             UUID categoryId, String category, String description,
                             long count, BigDecimal total, BigDecimal average,
                             String source, String coverage, String availability,
                             List<ExpenseMetricGroup> byBusiness, List<ExpenseMetricGroup> byCategory) {
    public ExpenseMetrics {
        byBusiness = List.copyOf(byBusiness);
        byCategory = List.copyOf(byCategory);
    }
}
