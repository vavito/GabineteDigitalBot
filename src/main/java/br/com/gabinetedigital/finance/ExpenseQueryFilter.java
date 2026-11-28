package br.com.gabinetedigital.finance;

import java.sql.Date;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Shared, typed filter semantics for expense search and deterministic metrics. */
public record ExpenseQueryFilter(LocalDate fromDate, LocalDate throughDate, UUID businessId,
                                 UUID categoryId, String description, SyncStatus syncStatus,
                                 UUID expenseId) {
    private static final long MAX_RANGE_DAYS = 3660;

    public enum SyncStatus { SYNCED, NOT_SYNCED }

    public ExpenseQueryFilter {
        if ((fromDate == null) != (throughDate == null))
            throw new IllegalArgumentException("Informe as duas datas do período ou deixe ambas em branco.");
        if (fromDate != null && (throughDate.isBefore(fromDate)
            || ChronoUnit.DAYS.between(fromDate, throughDate) > MAX_RANGE_DAYS))
            throw new IllegalArgumentException("Informe um período válido de até 10 anos.");
        if (description != null) {
            description = description.strip();
            if (description.isBlank()) description = null;
            if (description != null && description.length() > 100)
                throw new IllegalArgumentException("A busca na descrição aceita até 100 caracteres.");
        }
    }

    /** Returns only fixed SQL fragments; user values are always bound as parameters. */
    public String whereClause() {
        var clauses = new ArrayList<String>();
        if (fromDate != null) clauses.add("e.occurred_on >= ?");
        if (throughDate != null) clauses.add("e.occurred_on <= ?");
        if (businessId != null) clauses.add("e.business_id = ?");
        if (categoryId != null) clauses.add("e.category_id = ?");
        if (description != null) clauses.add("position(lower(?) in lower(e.description)) > 0");
        if (syncStatus == SyncStatus.SYNCED) clauses.add("e.sheet_synced_at is not null");
        if (syncStatus == SyncStatus.NOT_SYNCED) clauses.add("e.sheet_synced_at is null");
        if (expenseId != null) clauses.add("e.id = ?");
        return clauses.isEmpty() ? "" : " and " + String.join(" and ", clauses);
    }

    public Object[] parameters() {
        var values = new ArrayList<Object>();
        if (fromDate != null) values.add(Date.valueOf(fromDate));
        if (throughDate != null) values.add(Date.valueOf(throughDate));
        if (businessId != null) values.add(businessId);
        if (categoryId != null) values.add(categoryId);
        if (description != null) values.add(description);
        if (expenseId != null) values.add(expenseId);
        return values.toArray();
    }

    /** Length-prefixing keeps every filter unambiguous, including descriptions with separators. */
    public String cursorFingerprint() {
        var values = List.of(
            text(fromDate), text(throughDate), text(businessId), text(categoryId),
            text(description), text(syncStatus), text(expenseId));
        var result = new StringBuilder();
        for (String value : values) result.append(value.length()).append(':').append(value);
        return result.toString();
    }

    private static String text(Object value) { return value == null ? "" : value.toString(); }
}
