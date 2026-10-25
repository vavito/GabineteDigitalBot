package br.com.gabinetedigital.integration.google;

import br.com.gabinetedigital.ai.AssistantResult;
import br.com.gabinetedigital.ai.ToolRegistry;
import br.com.gabinetedigital.summary.SummarySnapshot;
import br.com.gabinetedigital.summary.SummarySourceId;
import br.com.gabinetedigital.summary.SummarySourceResult;
import br.com.gabinetedigital.telegram.TelegramSummaryFormatter;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Removes expired Gmail-derived content from the app database without deleting other summary sources. */
@Service
public class GoogleEmailRetentionService {
    private static final Logger log = LoggerFactory.getLogger(GoogleEmailRetentionService.class);
    private static final int BATCH_SIZE = 100;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final TelegramSummaryFormatter formatter;

    public GoogleEmailRetentionService(JdbcTemplate jdbc, ObjectMapper mapper,
                                       TelegramSummaryFormatter formatter) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.formatter = formatter;
    }

    @Scheduled(fixedDelayString = "${app.google.email-retention-cleanup-delay-ms:60000}")
    @Transactional
    public void purgeExpiredContent() {
        Timestamp now = Timestamp.from(Instant.now());
        List<ExpiredAssistantRequest> requests = jdbc.query("""
            SELECT id, conversation_id, status, result_json
            FROM assistant_requests
            WHERE email_data_expires_at <= ? AND result_json IS NOT NULL
            ORDER BY email_data_expires_at
            LIMIT 100
            """, (rs, rowNum) -> new ExpiredAssistantRequest(rs.getObject("id", UUID.class),
                rs.getObject("conversation_id", UUID.class), rs.getString("status"), rs.getString("result_json")), now);
        for (ExpiredAssistantRequest request : requests) purgeAssistantRequest(request, now);

        List<ExpiredSummary> summaries = jdbc.query("""
            SELECT id, summary_date, time_zone, snapshot_json
            FROM summary_runs
            WHERE email_data_expires_at <= ? AND snapshot_json IS NOT NULL
            ORDER BY email_data_expires_at
            LIMIT 100
            """, (rs, rowNum) -> mapSummary(rs), now);
        for (ExpiredSummary summary : summaries) purgeSummary(summary, now);

        int expiredDeliveries = jdbc.update("""
            UPDATE deliveries
            SET content = ?, email_data_expires_at = NULL, updated_at = ?
            WHERE email_data_expires_at <= ?
            """, GoogleEmailRetentionPolicy.EXPIRED_MARKER, now, now);

        if (!requests.isEmpty() || !summaries.isEmpty() || expiredDeliveries > 0)
            log.info("Expurgo de conteúdo derivado de e-mail: {} conversas, {} resumos, {} entregas diretas",
                requests.size(), summaries.size(), expiredDeliveries);
    }

    private void purgeAssistantRequest(ExpiredAssistantRequest request, Timestamp now) {
        String safeResult = redactAssistantResult(request);
        jdbc.update("""
            UPDATE assistant_requests
            SET result_json = ?, email_data_expires_at = NULL
            WHERE id = ? AND email_data_expires_at <= ?
            """, safeResult, request.id(), now);

        jdbc.update("""
            UPDATE conversation_messages
            SET content = ?, tool_context = NULL
            WHERE request_id = ? AND role = 'assistant'
            """, GoogleEmailRetentionPolicy.EXPIRED_MARKER, request.id());
    }

    private String redactAssistantResult(ExpiredAssistantRequest request) {
        try {
            AssistantResult result = mapper.readerFor(AssistantResult.class).readValue(request.resultJson());
            List<ToolRegistry.Result> retainedTools = result.toolResults() == null ? List.of()
                : result.toolResults().stream().filter(tool -> !"searchRecentEmails".equals(tool.name())).toList();
            return mapper.writeValueAsString(new AssistantResult(result.requestId(),
                result.conversationId() == null ? request.conversationId() : result.conversationId(),
                result.provider(), result.model(), result.status(), GoogleEmailRetentionPolicy.EXPIRED_MARKER,
                retainedTools, result.usage(), result.estimatedCostUsd(), result.durationMs()));
        } catch (RuntimeException malformedResult) {
            return mapper.writeValueAsString(new AssistantResult(request.id(), request.conversationId(),
                "retention", "redacted", request.status(), GoogleEmailRetentionPolicy.EXPIRED_MARKER,
                List.of(), null, null, 0));
        }
    }

    private void purgeSummary(ExpiredSummary expired, Timestamp now) {
        SummarySnapshot snapshot = readSummary(expired);
        List<SummarySourceResult> sources = snapshot.sources().stream()
            .map(source -> source.source() == SummarySourceId.GMAIL
                ? new SummarySourceResult(SummarySourceId.GMAIL, source.status(), List.of(),
                    source.status() == br.com.gabinetedigital.summary.SummarySourceStatus.AVAILABLE
                        ? "Trechos de e-mail removidos após sete dias." : source.message(), source.simulated())
                : source)
            .toList();
        SummarySnapshot sanitized = new SummarySnapshot(snapshot.request(), snapshot.generatedAt(), sources);
        String snapshotJson = mapper.writeValueAsString(sanitized);
        jdbc.update("""
            UPDATE summary_runs
            SET snapshot_json = ?, email_data_expires_at = NULL, updated_at = ?
            WHERE id = ? AND email_data_expires_at <= ?
            """, snapshotJson, now, expired.id(), now);

        String deliveryContent = formatter.format(sanitized);
        jdbc.update("""
            UPDATE deliveries
            SET content = ?, updated_at = ?
            WHERE id IN (
                SELECT delivery_id FROM telegram_scheduled_notifications
                WHERE source_type = 'SUMMARY' AND source_id = ? AND delivery_id IS NOT NULL
            )
            """, deliveryContent, now, expired.id());
    }

    private SummarySnapshot readSummary(ExpiredSummary expired) {
        try {
            return mapper.readerFor(SummarySnapshot.class).readValue(expired.snapshotJson());
        } catch (RuntimeException malformedSnapshot) {
            // Privacy takes precedence over preserving a malformed snapshot's unrelated sources.
            return new SummarySnapshot(new br.com.gabinetedigital.summary.SummaryRequest(
                expired.date(), ZoneId.of(expired.timeZone())), Instant.now(),
                List.of(SummarySourceResult.available(SummarySourceId.GMAIL, List.of(),
                    "Trechos de e-mail removidos após sete dias.", false)));
        }
    }

    private static ExpiredSummary mapSummary(ResultSet rs) throws SQLException {
        return new ExpiredSummary(rs.getObject("id", UUID.class), rs.getDate("summary_date").toLocalDate(),
            rs.getString("time_zone"), rs.getString("snapshot_json"));
    }

    private record ExpiredAssistantRequest(UUID id, UUID conversationId, String status, String resultJson) {}
    private record ExpiredSummary(UUID id, LocalDate date, String timeZone, String snapshotJson) {}
}
