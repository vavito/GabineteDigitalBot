package br.com.gabinetedigital.telegram;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Runs the approval callback consumer only when the Telegram worker is explicitly enabled. */
@Component
@ConditionalOnProperty(prefix = "app.telegram", name = {"enabled", "worker-enabled"}, havingValue = "true")
public class TelegramApprovalCallbackPoller {
    private final TelegramApprovalCallbackWorker worker;

    public TelegramApprovalCallbackPoller(TelegramApprovalCallbackWorker worker) {
        this.worker = worker;
    }

    @Scheduled(fixedDelayString = "${app.telegram.worker-delay-ms:1000}")
    public void processOne() {
        worker.processNext();
    }
}
