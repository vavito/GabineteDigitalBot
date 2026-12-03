package br.com.gabinetedigital.finance;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Keyset-paginated, read-only search over expenses recorded by the application. */
@Service
public class ExpenseSearchService {
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 50;
    private final JdbcTemplate jdbc;

    public ExpenseSearchService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record ExpenseRecord(UUID id, Instant createdAt, boolean creationTimeKnown,
                                LocalDate occurredOn, UUID businessId, String businessName,
                                BigDecimal amount, String currency, String category,
                                String description, String payer, String syncStatus) {}

    public record ExpenseSearchPage(List<ExpenseRecord> expenses, int limit, boolean hasMore,
                                    String nextCursor, String source, String coverage,
                                    String ordering) {
        public ExpenseSearchPage { expenses = List.copyOf(expenses); }
    }

    private record Cursor(Instant createdAt, UUID id) {}

    @Transactional(readOnly = true)
    public ExpenseSearchPage find(ExpenseQueryFilter filter, String cursorToken, Integer requestedLimit) {
        if (filter.businessId() != null && !existsBusiness(filter.businessId()))
            throw new IllegalArgumentException("O negócio informado não foi encontrado.");
        int limit = requestedLimit == null ? DEFAULT_LIMIT : requestedLimit;
        if (limit < 1 || limit > MAX_LIMIT)
            throw new IllegalArgumentException("A busca aceita de 1 a 50 despesas por página.");

        String fingerprint = fingerprint(filter.cursorFingerprint());
        Cursor cursor = decodeCursor(cursorToken, fingerprint);
        String cursorClause = "";
        var parameters = new ArrayList<>(List.of(filter.parameters()));
        if (cursor != null && cursor.createdAt() != null) {
            cursorClause = " and (e.created_at < ? or (e.created_at = ? and e.id < ?) or e.created_at is null)";
            Timestamp timestamp = Timestamp.from(cursor.createdAt());
            parameters.add(timestamp);
            parameters.add(timestamp);
            parameters.add(cursor.id());
        } else if (cursor != null) {
            cursorClause = " and e.created_at is null and e.id < ?";
            parameters.add(cursor.id());
        }
        parameters.add(limit + 1);

        List<ExpenseRecord> rows = jdbc.query("""
            select e.id, e.created_at, e.occurred_on, e.business_id,
                   coalesce(b.name, 'Sem negócio') as business_name, e.amount, e.currency,
                   e.category, e.description, e.payer,
                   case when e.sheet_synced_at is null then 'NOT_SYNCED' else 'SYNCED' end as sync_status
            from expenses e left join businesses b on b.id = e.business_id
            where e.deleted_at is null%s%s
            order by e.created_at desc nulls last, e.id desc
            limit ?
            """.formatted(filter.whereClause(), cursorClause), (rs, row) -> {
                Timestamp created = rs.getTimestamp("created_at");
                return new ExpenseRecord(rs.getObject("id", UUID.class), created == null ? null : created.toInstant(),
                    created != null, rs.getDate("occurred_on").toLocalDate(),
                    rs.getObject("business_id", UUID.class), rs.getString("business_name"),
                    rs.getBigDecimal("amount"), rs.getString("currency"), rs.getString("category"),
                    rs.getString("description"), rs.getString("payer"), rs.getString("sync_status"));
            }, parameters.toArray());

        boolean hasMore = rows.size() > limit;
        List<ExpenseRecord> page = rows.stream().limit(limit).toList();
        String next = hasMore && !page.isEmpty()
            ? encodeCursor(page.getLast(), fingerprint) : null;
        return new ExpenseSearchPage(page, limit, hasMore, next, "APP_DATABASE", "REQUESTED_PAGE_ONLY",
            "CREATED_AT_DESC_NULLS_LAST_ID_DESC; LEGACY_CREATION_TIME_UNKNOWN");
    }

    private boolean existsBusiness(UUID businessId) {
        return jdbc.queryForObject("select count(*) from businesses where id = ?", Integer.class, businessId) > 0;
    }

    private static String fingerprint(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 indisponível.", impossible);
        }
    }

    private static String encodeCursor(ExpenseRecord last, String fingerprint) {
        String raw = "1\n" + fingerprint + "\n"
            + (last.createdAt() == null ? "" : last.createdAt().toString()) + "\n" + last.id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(String token, String expectedFingerprint) {
        if (token == null || token.isBlank()) return null;
        if (token.length() > 512) throw new IllegalArgumentException("Cursor da busca inválido.");
        try {
            String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\n", -1);
            if (parts.length != 4 || !"1".equals(parts[0]) || !expectedFingerprint.equals(parts[1]))
                throw new IllegalArgumentException("O cursor não corresponde aos filtros atuais.");
            Instant created = parts[2].isEmpty() ? null : Instant.parse(parts[2]);
            return new Cursor(created, UUID.fromString(parts[3]));
        } catch (IllegalArgumentException invalid) {
            if (invalid.getMessage() != null && invalid.getMessage().startsWith("O cursor")) throw invalid;
            throw new IllegalArgumentException("Cursor da busca inválido.");
        }
    }
}
