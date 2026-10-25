package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Adds expiry markers for Gmail excerpts persisted in conversations, summaries, and Telegram deliveries. */
public class V23__track_google_email_content_expiration extends BaseJavaMigration {
    @Override
    public Integer getChecksum() {
        return 2026102401;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE assistant_requests ADD COLUMN email_data_expires_at TIMESTAMP WITH TIME ZONE");
            statement.execute("ALTER TABLE summary_runs ADD COLUMN email_data_expires_at TIMESTAMP WITH TIME ZONE");
            statement.execute("ALTER TABLE deliveries ADD COLUMN email_data_expires_at TIMESTAMP WITH TIME ZONE");
            statement.execute("CREATE INDEX ix_assistant_requests_email_expiry ON assistant_requests(email_data_expires_at)");
            statement.execute("CREATE INDEX ix_summary_runs_email_expiry ON summary_runs(email_data_expires_at)");
            statement.execute("CREATE INDEX ix_deliveries_email_expiry ON deliveries(email_data_expires_at)");
        }

        if (!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) return;

        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE assistant_requests
                SET email_data_expires_at = created_at + INTERVAL '7 days'
                WHERE result_json LIKE ? AND email_data_expires_at IS NULL
                """)) {
            statement.setString(1, "%searchRecentEmails%");
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE summary_runs
                SET email_data_expires_at = completed_at + INTERVAL '7 days'
                WHERE snapshot_json LIKE ? AND completed_at IS NOT NULL AND email_data_expires_at IS NULL
                """)) {
            statement.setString(1, "%\"source\":\"GMAIL\"%");
            statement.executeUpdate();
        }
        backfillTelegramReplyDeliveries(connection);
    }

    private static void backfillTelegramReplyDeliveries(Connection connection) throws Exception {
        try (Statement deliveries = connection.createStatement();
             ResultSet rows = deliveries.executeQuery("""
                 SELECT id, idempotency_key FROM deliveries
                 WHERE idempotency_key LIKE 'telegram:assistant:update:%'
                 """)) {
            while (rows.next()) {
                String key = rows.getString("idempotency_key");
                long updateId;
                try {
                    updateId = Long.parseLong(key.substring("telegram:assistant:update:".length()));
                } catch (RuntimeException invalidTelegramKey) {
                    continue;
                }
                UUID requestId = UUID.nameUUIDFromBytes(("gabinete-digital:telegram:update:" + updateId)
                        .getBytes(StandardCharsets.UTF_8));
                try (PreparedStatement findRequest = connection.prepareStatement("""
                        SELECT email_data_expires_at FROM assistant_requests WHERE id = ?
                        """)) {
                    findRequest.setObject(1, requestId);
                    try (ResultSet request = findRequest.executeQuery()) {
                        if (!request.next()) continue;
                        Timestamp expiresAt = request.getTimestamp("email_data_expires_at");
                        if (expiresAt == null) continue;
                        try (PreparedStatement updateDelivery = connection.prepareStatement("""
                                UPDATE deliveries SET email_data_expires_at = ? WHERE id = ?
                                """)) {
                            updateDelivery.setTimestamp(1, expiresAt);
                            updateDelivery.setObject(2, rows.getObject("id", UUID.class));
                            updateDelivery.executeUpdate();
                        }
                    }
                }
            }
        }
    }
}
