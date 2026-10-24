package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.ai.AssistantService;
import br.com.gabinetedigital.approval.ApprovalService;
import br.com.gabinetedigital.approval.PendingActionStatus;
import br.com.gabinetedigital.approval.TelegramApprovalNotificationService;
import br.com.gabinetedigital.conversation.Conversation;
import br.com.gabinetedigital.conversation.ConversationRepository;
import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobRecord;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.ObjectMapper;

/** Processes only Telegram updates and persists replies before completing their queue job. */
@Service
public class TelegramMessageWorker {
    private static final String WORKER_ID = "telegram-message-worker";
    private static final Duration LEASE = Duration.ofMinutes(3);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(15);
    private static final int MAX_DELIVERY_BYTES = 90_000;

    private final JobQueueService jobs;
    private final AssistantService assistant;
    private final ConversationRepository conversations;
    private final DeliveryService deliveries;
    private final ApprovalService approvals;
    private final TelegramApprovalNotificationService approvalNotifications;
    private final ObjectMapper objectMapper;

    public TelegramMessageWorker(JobQueueService jobs, AssistantService assistant,
                                 ConversationRepository conversations,
                                 DeliveryService deliveries, ApprovalService approvals,
                                 TelegramApprovalNotificationService approvalNotifications, ObjectMapper objectMapper) {
        this.jobs = jobs;
        this.assistant = assistant;
        this.conversations = conversations;
        this.deliveries = deliveries;
        this.approvals = approvals;
        this.approvalNotifications = approvalNotifications;
        this.objectMapper = objectMapper;
    }

    public Optional<TelegramMessageProcessingResult> processNext() {
        Optional<JobRecord> next = jobs.reserveNext(TelegramWebhookService.JOB_TYPE, WORKER_ID, LEASE);
        if (next.isEmpty()) return Optional.empty();
        JobRecord job = next.get();

        try {
            TelegramIncomingMessage message = objectMapper.readValue(job.payload(), TelegramIncomingMessage.class);
            validate(message);
            UUID requestId = stableId("telegram:update:" + message.updateId());
            UUID conversationId = stableId("telegram:chat:" + message.chatId());
            ensureConversation(conversationId);

            var reply = assistant.respond(requestId, conversationId, message.userId(), message.text());
            var pendingActionId = pendingActionId(reply);
            var approval = pendingActionId.flatMap(id -> approvals.find(id, message.userId()));
            var deliveryId = approval.filter(action -> action.status() == PendingActionStatus.PENDING)
                .map(action -> approvalNotifications.enqueue(action, message.chatId()))
                .orElseGet(() -> {
                    String content = boundedContent(reply.text());
                    var delivery = deliveries.create(new DeliverySubmission(
                        "telegram:assistant:update:" + message.updateId(), "TELEGRAM",
                        Long.toString(message.chatId()), content, 3));
                    return delivery.id();
                });

            jobs.complete(job.id(), job.claimToken());
            return Optional.of(new TelegramMessageProcessingResult(job.id(), requestId,
                deliveryId, reply.status()));
        } catch (RuntimeException failure) {
            jobs.fail(job.id(), job.claimToken(), RETRY_DELAY,
                "Falha ao processar atualizacao ou preparar resposta Telegram ("
                    + failure.getClass().getSimpleName() + ").");
            return Optional.empty();
        }
    }

    private static void validate(TelegramIncomingMessage message) {
        if (message == null || message.updateId() <= 0 || message.userId() <= 0
            || message.chatId() <= 0 || message.messageId() <= 0
            || message.text() == null || message.text().isBlank()) {
            throw new IllegalArgumentException("Atualizacao Telegram invalida.");
        }
    }

    private static UUID stableId(String value) {
        return UUID.nameUUIDFromBytes(("gabinete-digital:" + value).getBytes(StandardCharsets.UTF_8));
    }

    private Optional<UUID> pendingActionId(br.com.gabinetedigital.ai.AssistantResult result) {
        for (var toolResult : result.toolResults()) {
            if (!"completeTask".equals(toolResult.name()) || !toolResult.success() || toolResult.data() == null)
                continue;
            try {
                var data = objectMapper.valueToTree(toolResult.data());
                return Optional.of(UUID.fromString(data.path("pendingActionId").asString()));
            } catch (RuntimeException ignored) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private void ensureConversation(UUID conversationId) {
        if (conversations.existsById(conversationId)) return;
        try {
            conversations.saveAndFlush(new Conversation(conversationId));
        } catch (DataIntegrityViolationException concurrentCreate) {
            if (!conversations.existsById(conversationId)) throw concurrentCreate;
        }
    }

    private static String boundedContent(String content) {
        if (content == null || content.isBlank())
            throw new IllegalArgumentException("Resposta vazia do assistente.");
        if (content.getBytes(StandardCharsets.UTF_8).length <= MAX_DELIVERY_BYTES) return content;

        String suffix = "\n\n[Resposta reduzida para caber no limite de entrega.]";
        StringBuilder bounded = new StringBuilder();
        int bytes = 0;
        for (int offset = 0; offset < content.length();) {
            int codePoint = content.codePointAt(offset);
            String unit = new String(Character.toChars(codePoint));
            int unitBytes = unit.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + unitBytes + suffix.length() > MAX_DELIVERY_BYTES) break;
            bounded.append(unit);
            bytes += unitBytes;
            offset += Character.charCount(codePoint);
        }
        return bounded.append(suffix).toString();
    }
}
