package br.com.gabinetedigital.telegram;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TelegramAttachmentRepository {
    private final JdbcTemplate jdbc;

    public TelegramAttachmentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(TelegramAttachmentDescriptor descriptor, UUID attachmentId, long updateId, long userId,
                       long chatId, long messageId, UUID jobId, Instant receivedAt, Instant expiresAt) {
        jdbc.update("""
            insert into telegram_attachments
                (id, update_id, job_id, user_id, chat_id, message_id, kind, file_id, original_file_name,
                 declared_mime_type, declared_size_bytes, duration_seconds, status, received_at,
                 expires_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'QUEUED', ?, ?)
            """, attachmentId, updateId, jobId, userId, chatId, messageId, descriptor.kind().name(),
            descriptor.fileId(), cleanFileName(descriptor.fileName()), descriptor.mimeType(), descriptor.declaredSizeBytes(),
            descriptor.durationSeconds(), timestamp(receivedAt), timestamp(expiresAt));
        if (descriptor.caption() != null && !descriptor.caption().isBlank()) {
            jdbc.update("insert into telegram_attachment_captions (attachment_id, caption) values (?, ?)",
                attachmentId, descriptor.caption());
        }
    }

    public Optional<TelegramAttachmentRecord> find(UUID id) {
        return jdbc.query("""
            select id, file_id, kind, original_file_name, declared_mime_type, declared_size_bytes,
                   duration_seconds, received_at, expires_at, status, storage_object_path,
                   update_id, user_id, chat_id, message_id
            from telegram_attachments where id = ?
            """, TelegramAttachmentRepository::map, id).stream().findFirst();
    }

    public boolean markProcessing(UUID id) {
        return jdbc.update("update telegram_attachments set status = 'PROCESSING', last_error = null where id = ? and status in ('QUEUED', 'PROCESSING')", id) == 1;
    }

    public void markStored(UUID id, String objectPath, String mimeType, long size, String sha256,
                           Instant storedAt, Instant expiresAt) {
        jdbc.update("""
            update telegram_attachments set status = 'STORED', file_id = null, storage_object_path = ?,
                detected_mime_type = ?, stored_size_bytes = ?, content_sha256 = ?, stored_at = ?, expires_at = ?,
                last_error = null
            where id = ? and status in ('QUEUED', 'PROCESSING')
            """, objectPath, mimeType, size, sha256, timestamp(storedAt), timestamp(expiresAt), id);
    }

    public void markUploadTarget(UUID id, String objectPath) {
        jdbc.update("update telegram_attachments set storage_object_path = ? where id = ? and status = 'PROCESSING'",
            objectPath, id);
    }

    public void markRetryable(UUID id, String safeError) {
        jdbc.update("""
            update telegram_attachments set status = 'QUEUED', last_error = ?
            where id = ? and status <> 'STORED'
            """, truncate(safeError), id);
    }

    public void markFailed(UUID id, String safeError) {
        jdbc.update("delete from telegram_attachment_captions where attachment_id = ?", id);
        jdbc.update("""
            update telegram_attachments set status = 'FAILED', file_id = null, last_error = ?
            where id = ? and status <> 'STORED'
            """, truncate(safeError), id);
    }

    @Transactional
    public List<ExpiredTelegramAttachment> claimExpired(Instant now, int limit) {
        List<ExpiredTelegramAttachment> expired = jdbc.query("""
            select id, storage_object_path from telegram_attachments
            where (status = 'STORED' and expires_at <= ? and (delete_retry_at is null or delete_retry_at <= ?))
               or (status = 'FAILED' and storage_object_path is not null and expires_at <= ?)
               or (status = 'DELETING' and deleting_at <= ?)
            order by expires_at, id limit ? for update skip locked
            """, (rs, rowNum) -> new ExpiredTelegramAttachment(
                rs.getObject("id", UUID.class), rs.getString("storage_object_path")), timestamp(now), timestamp(now),
            timestamp(now), timestamp(now.minus(Duration.ofMinutes(10))), limit);
        for (ExpiredTelegramAttachment attachment : expired)
            jdbc.update("""
                update telegram_attachments set status = 'DELETING', deleting_at = ?, delete_retry_at = null
                where id = ? and status in ('STORED', 'FAILED', 'DELETING')
                """, timestamp(now), attachment.id());
        return List.copyOf(expired);
    }

    @Transactional
    public int expireQueued(Instant now, int limit) {
        List<UUID> queued = jdbc.query("""
            select id from telegram_attachments where status = 'QUEUED' and expires_at <= ?
            order by expires_at, id limit ? for update skip locked
            """, (rs, rowNum) -> rs.getObject("id", UUID.class), timestamp(now), limit);
        for (UUID id : queued) {
            jdbc.update("delete from telegram_attachment_captions where attachment_id = ?", id);
            jdbc.update("""
                update telegram_attachments set status = 'EXPIRED', file_id = null,
                    last_error = 'Arquivo expirou antes de ser processado.' where id = ? and status = 'QUEUED'
                """, id);
        }
        return queued.size();
    }

    public void markExpired(UUID id) {
        jdbc.update("delete from telegram_attachment_captions where attachment_id = ?", id);
        jdbc.update("""
            update telegram_attachments set status = 'EXPIRED', storage_object_path = null,
                detected_mime_type = null, stored_size_bytes = null, content_sha256 = null,
                deleting_at = null, delete_retry_at = null, last_error = null
            where id = ? and status = 'DELETING'
            """, id);
    }

    public Optional<String> caption(UUID id) {
        return jdbc.query("select caption from telegram_attachment_captions where attachment_id = ?",
            (rs, rowNum) -> rs.getString("caption"), id).stream().findFirst();
    }

    public void retryExpiration(UUID id, Instant nextAttemptAt) {
        jdbc.update("""
            update telegram_attachments set deleting_at = ?, delete_retry_at = null,
                last_error = 'A exclusão do arquivo será tentada novamente.'
            where id = ? and status = 'DELETING'
            """, timestamp(nextAttemptAt.plus(Duration.ofMinutes(10))), id);
    }

    private static TelegramAttachmentRecord map(ResultSet rs, int rowNum) throws SQLException {
        Long size = rs.getObject("declared_size_bytes", Long.class);
        Integer duration = rs.getObject("duration_seconds", Integer.class);
        Timestamp receivedAt = rs.getTimestamp("received_at");
        Timestamp expiresAt = rs.getTimestamp("expires_at");
        return new TelegramAttachmentRecord(rs.getObject("id", UUID.class), rs.getString("file_id"),
            TelegramAttachmentKind.valueOf(rs.getString("kind")), rs.getString("original_file_name"),
            rs.getString("declared_mime_type"), size, duration, receivedAt.toInstant(), expiresAt.toInstant(),
            rs.getString("status"), rs.getString("storage_object_path"), rs.getLong("update_id"),
            rs.getLong("user_id"), rs.getLong("chat_id"), rs.getLong("message_id"));
    }

    private static String cleanFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) return null;
        String leaf = fileName.replace('\\', '/');
        leaf = leaf.substring(leaf.lastIndexOf('/') + 1);
        leaf = leaf.replaceAll("[^A-Za-z0-9._-]", "_");
        if (leaf.isBlank()) return null;
        return leaf.length() > 255 ? leaf.substring(0, 255) : leaf;
    }

    private static String truncate(String value) {
        String safe = value == null || value.isBlank() ? "Falha ao processar anexo." : value.strip();
        return safe.length() <= 500 ? safe : safe.substring(0, 500);
    }

    private static Timestamp timestamp(Instant instant) {
        return Timestamp.from(instant);
    }

    record ExpiredTelegramAttachment(UUID id, String objectPath) {
    }
}
