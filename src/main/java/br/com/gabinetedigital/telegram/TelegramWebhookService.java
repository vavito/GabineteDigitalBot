package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobSubmission;
import br.com.gabinetedigital.integration.storage.AttachmentStorageGateway;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Authenticates Telegram webhook calls and durably queues one authorized private text update. */
@Service
public class TelegramWebhookService {
    public static final String JOB_TYPE = "TELEGRAM.UPDATE";
    public static final String ATTACHMENT_JOB_TYPE = "TELEGRAM.ATTACHMENT";
    public static final String APPROVAL_CALLBACK_JOB_TYPE = "TELEGRAM.APPROVAL_CALLBACK";
    public static final String SECRET_HEADER = "X-Telegram-Bot-Api-Secret-Token";
    private static final int MAX_TEXT_LENGTH = 4096;

    private final TelegramProperties properties;
    private final JdbcTemplate jdbc;
    private final JobQueueService jobs;
    private final ObjectMapper objectMapper;
    private final AttachmentProperties attachmentProperties;
    private final TelegramAttachmentRepository attachments;
    private final ObjectProvider<AttachmentStorageGateway> attachmentStorage;

    public TelegramWebhookService(TelegramProperties properties, JdbcTemplate jdbc,
                                  JobQueueService jobs, ObjectMapper objectMapper,
                                  AttachmentProperties attachmentProperties,
                                  TelegramAttachmentRepository attachments,
                                  ObjectProvider<AttachmentStorageGateway> attachmentStorage) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.objectMapper = objectMapper;
        this.attachmentProperties = attachmentProperties;
        this.attachments = attachments;
        this.attachmentStorage = attachmentStorage;
    }

    @Transactional
    public TelegramIngressResult accept(String suppliedSecret, JsonNode update) {
        authenticate(suppliedSecret);
        Long updateId = positiveLong(update == null ? null : update.get("update_id"));
        if (updateId == null || update == null || !update.isObject())
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNSUPPORTED, updateId, null);

        JsonNode callback = update.get("callback_query");
        if (callback != null && callback.isObject()) return acceptApprovalCallback(updateId, callback);

        JsonNode message = update.get("message");
        if (message == null || !message.isObject())
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNSUPPORTED, updateId, null);

        JsonNode sender = message.get("from");
        JsonNode chat = message.get("chat");
        long userId = positiveLong(sender == null ? null : sender.get("id")) == null
            ? -1 : positiveLong(sender.get("id"));
        long chatId = positiveLong(chat == null ? null : chat.get("id")) == null
            ? -1 : positiveLong(chat.get("id"));
        Long messageId = positiveLong(message.get("message_id"));
        if (userId < 0 || chatId < 0 || messageId == null
            || sender.path("is_bot").asBoolean(true)
            || !properties.requiredAllowedUserIdEquals(userId)
            || !"private".equals(chat.path("type").asText(""))
            || chatId != userId) {
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNAUTHORIZED, updateId, null);
        }

        TelegramAttachmentDescriptor attachment = extractAttachment(message);
        if (attachment != null) return acceptAttachment(updateId, userId, chatId, messageId, attachment);

        JsonNode textNode = message.get("text");
        if (textNode == null || !textNode.isTextual())
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNSUPPORTED, updateId, null);
        String text = textNode.asText();
        if (text.isBlank() || text.length() > MAX_TEXT_LENGTH)
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNSUPPORTED, updateId, null);

        TelegramIncomingMessage incoming = new TelegramIncomingMessage(updateId, userId, chatId, messageId, text);
        String payload = serialize(incoming);
        var job = enqueueOnce(updateId, userId, chatId, messageId, payload, payload, JOB_TYPE);
        return new TelegramIngressResult(job.status(), updateId, job.jobId());
    }

    private TelegramIngressResult acceptAttachment(long updateId, long userId, long chatId, long messageId,
                                                    TelegramAttachmentDescriptor descriptor) {
        if (!attachmentProperties.enabled() || attachmentStorage.getIfAvailable() == null
            || !supportedMetadata(descriptor)
            || (descriptor.declaredSizeBytes() != null
                && (descriptor.declaredSizeBytes() <= 0
                    || descriptor.declaredSizeBytes() > attachmentProperties.maxFileSizeBytes()))
            || (descriptor.durationSeconds() != null
                && descriptor.durationSeconds() > attachmentProperties.maxAudioDurationSeconds()))
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNSUPPORTED, updateId, null);

        UUID attachmentId = UUID.nameUUIDFromBytes(("gabinete-digital:telegram-attachment:" + updateId)
            .getBytes(StandardCharsets.UTF_8));
        Instant receivedAt = Instant.now();
        String jobPayload = serialize(new TelegramAttachmentJob(attachmentId));
        String hashPayload = serialize(descriptor);
        EnqueueResult job = enqueueOnce(updateId, userId, chatId, messageId, jobPayload, hashPayload,
            ATTACHMENT_JOB_TYPE);
        if (job.created()) {
            attachments.insert(descriptor, attachmentId, updateId, userId, chatId, messageId, job.jobId(),
                receivedAt, receivedAt.plus(Duration.ofDays(30)));
        }
        return new TelegramIngressResult(job.status(), updateId, job.jobId());
    }

    private static TelegramAttachmentDescriptor extractAttachment(JsonNode message) {
        JsonNode document = message.get("document");
        if (document != null && document.isObject()) return descriptor(document, TelegramAttachmentKind.DOCUMENT,
            message, null);
        JsonNode voice = message.get("voice");
        if (voice != null && voice.isObject()) return descriptor(voice, TelegramAttachmentKind.VOICE, message,
            "audio/ogg");
        JsonNode audio = message.get("audio");
        if (audio != null && audio.isObject()) return descriptor(audio, TelegramAttachmentKind.AUDIO, message, null);
        JsonNode photos = message.get("photo");
        if (photos != null && photos.isArray() && !photos.isEmpty()) {
            JsonNode largest = null;
            long largestScore = -1;
            for (JsonNode photo : photos) {
                long fileSize = photo.path("file_size").asLong(-1);
                long score = fileSize >= 0 ? fileSize : photo.path("width").asLong(0) * photo.path("height").asLong(0);
                if (largest == null || score > largestScore) {
                    largest = photo;
                    largestScore = score;
                }
            }
            return descriptor(largest, TelegramAttachmentKind.PHOTO, message, "image/jpeg");
        }
        return null;
    }

    private static TelegramAttachmentDescriptor descriptor(JsonNode file, TelegramAttachmentKind kind,
                                                            JsonNode message, String defaultMime) {
        JsonNode fileId = file.get("file_id");
        if (fileId == null || !fileId.isTextual()) return null;
        JsonNode fileSizeNode = file.get("file_size");
        Long fileSize = fileSizeNode != null && fileSizeNode.isIntegralNumber() && fileSizeNode.canConvertToLong()
            && fileSizeNode.longValue() >= 0 ? fileSizeNode.longValue() : null;
        JsonNode durationNode = file.get("duration");
        Integer duration = durationNode != null && durationNode.isIntegralNumber() && durationNode.canConvertToInt()
            && durationNode.intValue() >= 0 ? durationNode.intValue() : null;
        String fileName = file.path("file_name").asString(null);
        String mimeType = file.path("mime_type").asString(defaultMime);
        String caption = message.path("caption").asString("");
        if (caption.length() > 1024) return null;
        return new TelegramAttachmentDescriptor(fileId.asString(), kind, fileName, mimeType, fileSize, duration, caption);
    }

    private static boolean supportedMetadata(TelegramAttachmentDescriptor descriptor) {
        if (descriptor.fileId() == null || descriptor.fileId().isBlank() || descriptor.fileId().length() > 512)
            return false;
        if (descriptor.mimeType() != null && descriptor.mimeType().length() > 200) return false;
        if (descriptor.kind() == TelegramAttachmentKind.PHOTO) return true;
        String name = descriptor.fileName() == null ? "" : descriptor.fileName().toLowerCase(java.util.Locale.ROOT);
        String mime = descriptor.mimeType() == null ? "" : descriptor.mimeType().toLowerCase(java.util.Locale.ROOT);
        return switch (descriptor.kind()) {
            case DOCUMENT -> name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")
                || mime.equals("image/jpeg") || mime.equals("image/png")
                || name.endsWith(".pdf") || mime.equals("application/pdf")
                || name.endsWith(".docx") || mime.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
            case AUDIO -> name.endsWith(".ogg") || mime.equals("audio/ogg") || mime.equals("application/ogg")
                || name.endsWith(".mp3") || mime.equals("audio/mpeg") || name.endsWith(".m4a")
                || mime.equals("audio/mp4") || mime.equals("audio/x-m4a");
            case VOICE -> mime.equals("audio/ogg") || mime.equals("application/ogg")
                || name.endsWith(".ogg") || name.endsWith(".oga");
            case PHOTO -> true;
        };
    }

    private TelegramIngressResult acceptApprovalCallback(long updateId, JsonNode callback) {
        JsonNode sender = callback.get("from");
        JsonNode message = callback.get("message");
        JsonNode chat = message == null ? null : message.get("chat");
        long userId = positiveLong(sender == null ? null : sender.get("id")) == null
            ? -1 : positiveLong(sender.get("id"));
        long chatId = positiveLong(chat == null ? null : chat.get("id")) == null
            ? -1 : positiveLong(chat.get("id"));
        Long messageId = positiveLong(message == null ? null : message.get("message_id"));
        JsonNode callbackIdNode = callback.get("id");
        JsonNode dataNode = callback.get("data");
        if (userId < 0 || chatId < 0 || messageId == null
            || sender.path("is_bot").asBoolean(true)
            || !properties.requiredAllowedUserIdEquals(userId)
            || !"private".equals(chat.path("type").asText("")) || chatId != userId)
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNAUTHORIZED, updateId, null);
        if (callbackIdNode == null || !callbackIdNode.isTextual() || callbackIdNode.asString().isBlank()
            || callbackIdNode.asString().length() > 200 || dataNode == null || !dataNode.isTextual()
            )
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNSUPPORTED, updateId, null);

        var description = ProjurisDevQuery.DESCRIPTION_CALLBACK.matcher(dataNode.asString());
        if (description.matches()) {
            var request = new TelegramIncomingMessage(updateId, userId, chatId, messageId,
                "/projuris descricao " + description.group(1));
            String payload = serialize(request);
            var job = enqueueOnce(updateId, userId, chatId, messageId, payload, payload, JOB_TYPE);
            return new TelegramIngressResult(job.status(), updateId, job.jobId());
        }
        if (TelegramApprovalCallbackData.parse(dataNode.asString()).isEmpty())
            return new TelegramIngressResult(TelegramIngressStatus.IGNORED_UNSUPPORTED, updateId, null);

        var incoming = new TelegramApprovalCallback(updateId, userId, chatId, messageId,
            callbackIdNode.asString(), dataNode.asString());
        String payload = serialize(incoming);
        var job = enqueueOnce(updateId, userId, chatId, messageId, payload, payload, APPROVAL_CALLBACK_JOB_TYPE);
        var status = job.status() == TelegramIngressStatus.QUEUED
            ? TelegramIngressStatus.QUEUED_APPROVAL_CALLBACK : job.status();
        return new TelegramIngressResult(status, updateId, job.jobId());
    }

    private EnqueueResult enqueueOnce(long updateId, long userId, long chatId, long messageId,
                                     String payload, String hashPayload, String jobType) {
        String payloadHash = sha256(hashPayload);
        lockIdempotencyGuard();
        List<ExistingReceipt> existing = jdbc.query("""
            select payload_hash, job_id from telegram_update_receipts where update_id = ?
            """, (rs, row) -> mapReceipt(rs), updateId);
        if (!existing.isEmpty()) {
            ExistingReceipt receipt = existing.getFirst();
            TelegramIngressStatus status = MessageDigest.isEqual(
                receipt.payloadHash().getBytes(StandardCharsets.US_ASCII),
                payloadHash.getBytes(StandardCharsets.US_ASCII))
                    ? TelegramIngressStatus.DUPLICATE : TelegramIngressStatus.CONFLICTING_REPLAY;
            return new EnqueueResult(status, status == TelegramIngressStatus.DUPLICATE ? receipt.jobId() : null, false);
        }

        int maxAttempts = ATTACHMENT_JOB_TYPE.equals(jobType) ? 5 : 3;
        var job = jobs.enqueue(new JobSubmission(jobType, payload, maxAttempts));
        jdbc.update("""
            insert into telegram_update_receipts
                (update_id, user_id, chat_id, message_id, payload_hash, job_id, received_at)
            values (?, ?, ?, ?, ?, ?, ?)
            """, updateId, userId, chatId, messageId, payloadHash, job.id(), Timestamp.from(Instant.now()));
        return new EnqueueResult(TelegramIngressStatus.QUEUED, job.id(), true);
    }

    private void authenticate(String suppliedSecret) {
        String expected = properties.webhookSecret();
        if (suppliedSecret == null || expected == null || expected.isBlank()
            || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                suppliedSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new TelegramWebhookAuthenticationException();
        }
    }

    private void lockIdempotencyGuard() {
        List<Integer> guard = jdbc.query(
            "select id from telegram_update_idempotency_guard where id = 1 for update",
            (rs, row) -> rs.getInt("id"));
        if (guard.isEmpty()) throw new IllegalStateException("Protecao de reenvio do Telegram nao inicializada.");
    }

    private String serialize(Object message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Nao foi possivel preparar a mensagem Telegram para a fila.");
        }
    }

    private static Long positiveLong(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) return null;
        long number = value.longValue();
        return number > 0 ? number : null;
    }

    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 indisponivel.", impossible);
        }
    }

    private static ExistingReceipt mapReceipt(ResultSet rs) throws SQLException {
        return new ExistingReceipt(rs.getString("payload_hash"), rs.getObject("job_id", UUID.class));
    }

    private record ExistingReceipt(String payloadHash, UUID jobId) {
    }
    private record EnqueueResult(TelegramIngressStatus status, UUID jobId, boolean created) {}
}
