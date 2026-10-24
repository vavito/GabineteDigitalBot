package br.com.gabinetedigital.telegram;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Optional poller for queued Telegram input; kept off until explicitly enabled. */
@Component
@ConditionalOnProperty(prefix = "app.telegram", name = {"enabled", "worker-enabled"}, havingValue = "true")
public class TelegramMessagePoller {
    private final TelegramMessageWorker worker;

    public TelegramMessagePoller(TelegramMessageWorker worker) {
        this.worker = worker;
    }

    @Scheduled(fixedDelayString = "${app.telegram.worker-delay-ms:1000}")
    public void processOne() {
        worker.processNext();
    }
}
