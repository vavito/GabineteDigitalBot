package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FinanceSpreadsheetSyncFinalizer {
    private final DeliveryService deliveries;
    private final JobQueueService jobs;

    public FinanceSpreadsheetSyncFinalizer(DeliveryService deliveries, JobQueueService jobs) {
        this.deliveries = deliveries;
        this.jobs = jobs;
    }

    @Transactional
    public void complete(JobRecord job, long recipient, String message) {
        if (recipient > 0) deliveries.create(new DeliverySubmission("telegram:finance-sheet-sync:" + job.id(), "TELEGRAM",
            Long.toString(recipient), message, 3));
        jobs.complete(job.id(), job.claimToken());
    }

    @Transactional
    public void fail(JobRecord job, long recipient, String message, String error) {
        if (recipient > 0) deliveries.create(new DeliverySubmission("telegram:finance-sheet-sync-failure:" + job.id(), "TELEGRAM",
            Long.toString(recipient), message, 3));
        jobs.failPermanently(job.id(), job.claimToken(), error);
    }
}
