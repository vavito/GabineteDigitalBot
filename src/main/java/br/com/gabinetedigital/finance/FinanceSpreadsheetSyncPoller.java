package br.com.gabinetedigital.finance;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "app.google.spreadsheets", name = "enabled", havingValue = "true")
public class FinanceSpreadsheetSyncPoller {
    private final FinanceSpreadsheetSyncWorker worker;

    public FinanceSpreadsheetSyncPoller(FinanceSpreadsheetSyncWorker worker) {
        this.worker = worker;
    }

    @Scheduled(fixedDelayString = "${app.google.spreadsheets.worker-delay-ms:5000}")
    public void processOne() {
        worker.processNext();
    }
}
