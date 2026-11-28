package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.approval.ApprovalService;
import br.com.gabinetedigital.jobs.JobRecord;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Applies one authenticated Telegram decision outside the reply/job transaction. */
@Service
public class TelegramApprovalCallbackHandler {
    private final ObjectMapper mapper;
    private final ApprovalService approvals;
    private final TelegramApprovalCallbackFinalizer finalizer;

    public TelegramApprovalCallbackHandler(ObjectMapper mapper, ApprovalService approvals,
                                           TelegramApprovalCallbackFinalizer finalizer) {
        this.mapper = mapper;
        this.approvals = approvals;
        this.finalizer = finalizer;
    }

    public HandledCallback handle(JobRecord job) {
        if (!TelegramWebhookService.APPROVAL_CALLBACK_JOB_TYPE.equals(job.type()))
            throw new IllegalArgumentException("Trabalho de callback nao suportado.");
        TelegramApprovalCallback callback = mapper.readValue(job.payload(), TelegramApprovalCallback.class);
        var parsed = TelegramApprovalCallbackData.parse(callback.data())
            .orElseThrow(() -> new IllegalArgumentException("Botao de aprovacao invalido."));
        var resolution = approvals.decide(parsed.actionId(), callback.userId(), parsed.decision());
        finalizer.complete(job, callback, resolution.message());
        return new HandledCallback(callback.callbackQueryId(), resolution.message());
    }

    public record HandledCallback(String callbackQueryId, String answerText) {}
}
