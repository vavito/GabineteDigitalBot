package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.integration.storage.AttachmentStorageGateway;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobRecord;
import br.com.gabinetedigital.jobs.JobStatus;
import br.com.gabinetedigital.integration.storage.AttachmentStorageException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Downloads, validates and stores private attachments from authorized Telegram jobs. */
@Service
@ConditionalOnProperty(prefix = "app.attachments", name = "enabled", havingValue = "true")
public class TelegramAttachmentWorker {
    private static final String WORKER_ID = "telegram-attachment-worker";
    private static final Duration LEASE = Duration.ofMinutes(30);
    private static final Duration RETRY_DELAY = Duration.ofHours(6);
    private static final Duration FILE_RETENTION = Duration.ofDays(30);

    private final JobQueueService jobs;
    private final TelegramAttachmentRepository attachments;
    private final TelegramAttachmentDownloader downloader;
    private final TelegramAttachmentValidator validator;
    private final ObjectProvider<AttachmentStorageGateway> storageProvider;
    private final ObjectProvider<TelegramAudioProcessor> audioProcessorProvider;
    private final ObjectProvider<TelegramDocumentExtractionProcessor> documentExtractionProcessorProvider;
    private final ObjectProvider<TelegramPdfAnalysisProcessor> pdfAnalysisProcessorProvider;
    private final AttachmentProperties properties;
    private final ObjectMapper mapper;

    public TelegramAttachmentWorker(JobQueueService jobs, TelegramAttachmentRepository attachments,
                                    TelegramAttachmentDownloader downloader, TelegramAttachmentValidator validator,
                                    ObjectProvider<AttachmentStorageGateway> storageProvider,
                                    ObjectProvider<TelegramAudioProcessor> audioProcessorProvider,
                                    ObjectProvider<TelegramDocumentExtractionProcessor> documentExtractionProcessorProvider,
                                    ObjectProvider<TelegramPdfAnalysisProcessor> pdfAnalysisProcessorProvider,
                                    AttachmentProperties properties, ObjectMapper mapper) {
        this.jobs = jobs;
        this.attachments = attachments;
        this.downloader = downloader;
        this.validator = validator;
        this.storageProvider = storageProvider;
        this.audioProcessorProvider = audioProcessorProvider;
        this.documentExtractionProcessorProvider = documentExtractionProcessorProvider;
        this.pdfAnalysisProcessorProvider = pdfAnalysisProcessorProvider;
        this.properties = properties;
        this.mapper = mapper;
    }

    public Optional<UUID> processNext() {
        AttachmentStorageGateway storage = storageProvider.getIfAvailable();
        if (!properties.enabled() || storage == null) return Optional.empty();
        Optional<JobRecord> next = jobs.reserveNext(TelegramWebhookService.ATTACHMENT_JOB_TYPE, WORKER_ID, LEASE);
        if (next.isEmpty()) return Optional.empty();
        JobRecord job = next.get();
        TelegramAttachmentJob reference;
        try {
            reference = mapper.readValue(job.payload(), TelegramAttachmentJob.class);
            if (reference == null || reference.attachmentId() == null) throw new IllegalArgumentException();
        } catch (RuntimeException invalidPayload) {
            jobs.complete(job.id(), job.claimToken());
            return Optional.empty();
        }

        TelegramAttachmentRecord attachment = attachments.find(reference.attachmentId()).orElse(null);
        if (attachment == null || "STORED".equals(attachment.status()) || "FAILED".equals(attachment.status())
            || "EXPIRED".equals(attachment.status())) {
            jobs.complete(job.id(), job.claimToken());
            return Optional.ofNullable(reference.attachmentId());
        }

        try {
            if (attachment.expiresAt().isBefore(Instant.now()))
                throw new TelegramAttachmentException("Arquivo venceu antes do download.", true);
            if (attachment.durationSeconds() != null
                && attachment.durationSeconds() > properties.maxAudioDurationSeconds())
                throw new TelegramAttachmentException("Áudio acima do limite de duração.", true);
            if (!attachments.markProcessing(attachment.id())) {
                jobs.complete(job.id(), job.claimToken());
                return Optional.of(attachment.id());
            }
            byte[] content = downloader.download(attachment.fileId(), properties.maxFileSizeBytes()).content();
            ValidatedAttachment detected = validator.validate(attachment, content, properties.maxFileSizeBytes());
            String objectPath = "telegram/" + attachment.id() + "." + detected.extension();
            attachments.markUploadTarget(attachment.id(), objectPath);
            storage.store(objectPath, content, detected.mimeType());
            Instant storedAt = Instant.now();
            attachments.markStored(attachment.id(), objectPath, detected.mimeType(), content.length,
                sha256(content), storedAt, storedAt.plus(FILE_RETENTION));
            if (attachment.kind() == TelegramAttachmentKind.AUDIO || attachment.kind() == TelegramAttachmentKind.VOICE) {
                TelegramAudioProcessor audioProcessor = audioProcessorProvider.getIfAvailable();
                if (audioProcessor != null) audioProcessor.process(attachment, content, detected);
            }
            if ("image/jpeg".equals(detected.mimeType()) || "image/png".equals(detected.mimeType())) {
                TelegramDocumentExtractionProcessor extraction = documentExtractionProcessorProvider.getIfAvailable();
                if (extraction != null) extraction.process(attachment, content, detected);
            }
            if ("application/pdf".equals(detected.mimeType())) {
                TelegramPdfAnalysisProcessor pdfAnalysis = pdfAnalysisProcessorProvider.getIfAvailable();
                if (pdfAnalysis != null) pdfAnalysis.process(attachment, content);
            }
            jobs.complete(job.id(), job.claimToken());
            return Optional.of(attachment.id());
        } catch (TelegramAttachmentException | AttachmentStorageException failure) {
            if (failure instanceof TelegramAttachmentException telegramFailure && !telegramFailure.permanent()
                || failure instanceof AttachmentStorageException) {
                retryOrFinish(job, attachment.id(), failure);
            } else {
                attachments.markFailed(attachment.id(), safeFailure(failure));
                jobs.complete(job.id(), job.claimToken());
            }
            return Optional.of(attachment.id());
        } catch (RuntimeException failure) {
            retryOrFinish(job, attachment.id(), failure);
            return Optional.of(attachment.id());
        }
    }

    public int expireNextBatch() {
        AttachmentStorageGateway storage = storageProvider.getIfAvailable();
        if (!properties.enabled() || storage == null) return 0;
        Instant now = Instant.now();
        attachments.expireQueued(now, 20);
        var expired = attachments.claimExpired(now, 20);
        for (var attachment : expired) {
            try {
                storage.delete(attachment.objectPath());
                attachments.markExpired(attachment.id());
            } catch (RuntimeException failure) {
                attachments.retryExpiration(attachment.id(), Instant.now().plus(Duration.ofHours(1)));
            }
        }
        return expired.size();
    }

    private void retryOrFinish(JobRecord job, UUID attachmentId, RuntimeException failure) {
        JobRecord failed = jobs.fail(job.id(), job.claimToken(), RETRY_DELAY,
            "Falha temporária ao buscar ou armazenar anexo (" + failure.getClass().getSimpleName() + ").");
        if (failed.status() == JobStatus.FAILED) attachments.markFailed(attachmentId, safeFailure(failure));
        else attachments.markRetryable(attachmentId, "Nova tentativa agendada para falha temporária.");
    }

    private String safeFailure(RuntimeException failure) {
        return switch (failure) {
            case TelegramAttachmentException ignored -> "Arquivo inválido, expirado ou fora dos limites permitidos.";
            case AttachmentStorageException ignored -> "Falha ao gravar o arquivo no armazenamento privado.";
            default -> "Falha interna ao processar o anexo.";
        };
    }

    private String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 indisponível.", impossible);
        }
    }
}
