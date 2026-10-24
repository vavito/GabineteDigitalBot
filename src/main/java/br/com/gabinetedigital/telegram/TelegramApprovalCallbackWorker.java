package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.jobs.JobQueueService;
import java.time.Duration;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** Processes approval callbacks only; deciding, local execution, reply delivery, and job completion are atomic. */
@Service
public class TelegramApprovalCallbackWorker {
    private static final String WORKER_ID = "telegram-approval-callback-worker";
    private static final Duration LEASE = Duration.ofSeconds(45);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(15);

    private final JobQueueService jobs;
    private final TelegramApprovalCallbackHandler handler;
    private final ObjectProvider<TelegramCallbackAnswerGateway> answerGateway;

    public TelegramApprovalCallbackWorker(JobQueueService jobs, TelegramApprovalCallbackHandler handler,
                                          ObjectProvider<TelegramCallbackAnswerGateway> answerGateway) {
        this.jobs = jobs;
        this.handler = handler;
        this.answerGateway = answerGateway;
    }

    public boolean processNext() {
        var next = jobs.reserveNext(TelegramWebhookService.APPROVAL_CALLBACK_JOB_TYPE, WORKER_ID, LEASE);
        if (next.isEmpty()) return false;
        var job = next.get();
        try {
            var result = handler.handle(job);
            answerGateway.ifAvailable(gateway -> {
                try { gateway.answerCallback(result.callbackQueryId(), "Resposta registrada."); }
                catch (RuntimeException ignored) { /* The durable reply delivery is authoritative. */ }
            });
            return true;
        } catch (RuntimeException failure) {
            jobs.fail(job.id(), job.claimToken(), RETRY_DELAY,
                "Falha ao processar uma decisao de aprovacao Telegram (" + failure.getClass().getSimpleName() + ").");
            return false;
        }
    }
}
