package br.com.gabinetedigital.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Deterministic summaries from the app's recorded expenses; no LLM arithmetic. */
@Service
public class ExpenseMetricsService {
    private final JdbcTemplate jdbc;

    public ExpenseMetricsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public ExpenseMetrics summarize(LocalDate from, LocalDate through, UUID businessId) {
        return summarize(from, through, businessId, null, null, null);
    }

    @Transactional(readOnly = true)
    public ExpenseMetrics summarizeSynced(LocalDate from, LocalDate through) {
        return summarize(from, through, null, null, null, null, ExpenseQueryFilter.SyncStatus.SYNCED);
    }

    @Transactional(readOnly = true)
    public ExpenseMetrics summarize(LocalDate from, LocalDate through, UUID businessId,
                                    UUID categoryId, String category, String description) {
        return summarize(from, through, businessId, categoryId, category, description, null);
    }

    private ExpenseMetrics summarize(LocalDate from, LocalDate through, UUID businessId,
                                     UUID categoryId, String category, String description,
                                     ExpenseQueryFilter.SyncStatus syncStatus) {
        var filter = new ExpenseQueryFilter(from, through, businessId, categoryId, description, syncStatus, null);
        if (businessId != null && !existsBusiness(businessId))
            throw new IllegalArgumentException("O negócio informado não foi encontrado.");

        String where = filter.whereClause();
        Object[] args = filter.parameters();
        var totals = jdbc.queryForMap("""
            select count(*) as total_count, coalesce(sum(e.amount), 0)::numeric(19,2) as total_amount
            from expenses e where e.deleted_at is null%s
            """.formatted(where), args);
        long count = ((Number) totals.get("total_count")).longValue();
        BigDecimal total = (BigDecimal) totals.get("total_amount");
        BigDecimal average = count == 0 ? BigDecimal.ZERO : total.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
        List<ExpenseMetricGroup> byBusiness = jdbc.query("""
            select coalesce(b.name, 'Sem negócio') as label, count(*) as total_count, sum(e.amount) as total_amount
            from expenses e left join businesses b on b.id = e.business_id
            where e.deleted_at is null%s
            group by e.business_id, b.name order by sum(e.amount) desc, label
            """.formatted(where), (rs, row) -> new ExpenseMetricGroup(rs.getString("label"),
                rs.getLong("total_count"), rs.getBigDecimal("total_amount")), args);
        List<ExpenseMetricGroup> byCategory = jdbc.query("""
            select e.category as label, count(*) as total_count, sum(e.amount) as total_amount
            from expenses e
            where e.deleted_at is null%s
            group by e.category order by sum(e.amount) desc, e.category
            """.formatted(where), (rs, row) -> new ExpenseMetricGroup(rs.getString("label"),
                rs.getLong("total_count"), rs.getBigDecimal("total_amount")), args);
        return new ExpenseMetrics(from, through, businessId, categoryId, category, filter.description(),
            count, total, average, "APP_DATABASE", "ALL_MATCHING_EXPENSES", "AVAILABLE", byBusiness, byCategory);
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public FinancialDashboard.Data dashboard() {
        var entries = jdbc.query("""
            select e.occurred_on, e.description, coalesce(c.canonical_name, e.category), e.amount
            from expenses e left join expense_categories c on c.id = e.category_id
            where e.deleted_at is null and e.sheet_synced_at is not null
            order by e.occurred_on desc, e.created_at desc nulls last, e.id desc
            """, (rs, row) -> new FinancialDashboard.Entry(rs.getObject(1, LocalDate.class), rs.getString(2),
                rs.getString(3), rs.getBigDecimal(4)));
        var categories = jdbc.queryForList("""
            select canonical_name from expense_categories where active = true order by canonical_name
            """, String.class);
        return new FinancialDashboard.Data(entries, categories, java.time.Instant.now());
    }

    @Transactional(readOnly = true)
    public List<ExpenseSheetRow> expenses(List<java.util.UUID> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 20)
            throw new IllegalArgumentException("A exportação deve conter de 1 a 20 despesas.");
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        return jdbc.query("""
            select e.id, e.occurred_on, coalesce(b.name, 'Sem negócio') as business_name,
                   coalesce(b.financial_context, 'UNASSIGNED') as financial_context,
                   e.amount, e.currency, e.category, e.description, e.payer
            from expenses e left join businesses b on b.id = e.business_id
            where e.deleted_at is null and e.id in (%s)
            order by e.occurred_on, e.id
            """.formatted(placeholders), (rs, row) -> new ExpenseSheetRow(
                rs.getObject("id", java.util.UUID.class), rs.getDate("occurred_on").toLocalDate(),
                rs.getString("business_name"), rs.getString("financial_context"), rs.getBigDecimal("amount"),
                rs.getString("currency"), rs.getString("category"), rs.getString("description"), rs.getString("payer")),
            ids.toArray());
    }

    private boolean existsBusiness(UUID businessId) {
        return jdbc.queryForObject("select count(*) from businesses where id = ?", Integer.class, businessId) > 0;
    }

    public record ExpenseSheetRow(java.util.UUID id, LocalDate occurredOn, String businessName,
                                  String financialContext, BigDecimal amount, String currency,
                                  String category, String description, String payer) {}
}
