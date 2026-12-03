package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Persists the callback reply and job completion together, after the provider call has finished. */
@Service
public class TelegramApprovalCallbackFinalizer {
    private final DeliveryService deliveries;
    private final JobQueueService jobs;

    public TelegramApprovalCallbackFinalizer(DeliveryService deliveries, JobQueueService jobs) {
        this.deliveries = deliveries;
        this.jobs = jobs;
    }

    @Transactional
    public void complete(JobRecord job, TelegramApprovalCallback callback, String message) {
        deliveries.create(new DeliverySubmission("telegram:approval-result:" + callback.updateId(),
            "TELEGRAM", Long.toString(callback.chatId()), message, 3));
        jobs.complete(job.id(), job.claimToken());
    }
}
