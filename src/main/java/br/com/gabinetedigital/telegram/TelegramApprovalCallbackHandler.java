package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.approval.ApprovalService;
import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Applies one authenticated Telegram decision, records its user-visible result, then completes the callback job. */
@Service
public class TelegramApprovalCallbackHandler {
    private final ObjectMapper mapper;
    private final ApprovalService approvals;
    private final DeliveryService deliveries;
    private final JobQueueService jobs;

    public TelegramApprovalCallbackHandler(ObjectMapper mapper, ApprovalService approvals,
                                           DeliveryService deliveries, JobQueueService jobs) {
        this.mapper = mapper;
        this.approvals = approvals;
        this.deliveries = deliveries;
        this.jobs = jobs;
    }

    @Transactional
    public HandledCallback handle(JobRecord job) {
        if (!TelegramWebhookService.APPROVAL_CALLBACK_JOB_TYPE.equals(job.type()))
            throw new IllegalArgumentException("Trabalho de callback nao suportado.");
        TelegramApprovalCallback callback = mapper.readValue(job.payload(), TelegramApprovalCallback.class);
        var parsed = TelegramApprovalCallbackData.parse(callback.data())
            .orElseThrow(() -> new IllegalArgumentException("Botao de aprovacao invalido."));
        var resolution = approvals.decide(parsed.actionId(), callback.userId(), parsed.decision());
        deliveries.create(new DeliverySubmission("telegram:approval-result:" + callback.updateId(),
            "TELEGRAM", Long.toString(callback.chatId()), resolution.message(), 3));
        jobs.complete(job.id(), job.claimToken());
        return new HandledCallback(callback.callbackQueryId(), resolution.message());
    }

    public record HandledCallback(String callbackQueryId, String answerText) {}
}
