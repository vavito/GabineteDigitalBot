package br.com.gabinetedigital.summary;

import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Small poller for one personal bot deployment; the database enforces one run per local date. */
@Component
@ConditionalOnProperty(prefix = "app.summary", name = "enabled", havingValue = "true", matchIfMissing = true)
public class DailySummaryPoller {
    private final SummaryRunService runs;
    private final DailySummaryWorker worker;

    public DailySummaryPoller(SummaryRunService runs, DailySummaryWorker worker) {
        this.runs = runs;
        this.worker = worker;
    }

    @Scheduled(cron = "0 * * * * *", zone = "America/Sao_Paulo")
    public void enqueueToday() {
        runs.scheduleCurrentDate(Instant.now());
    }

    @Scheduled(fixedDelayString = "${app.summary.worker-delay-ms:5000}")
    public void processOne() {
        worker.processNext();
    }
}
