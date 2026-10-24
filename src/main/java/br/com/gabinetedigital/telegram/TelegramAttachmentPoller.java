package br.com.gabinetedigital.telegram;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "app.telegram", name = {"enabled", "worker-enabled"}, havingValue = "true")
@ConditionalOnProperty(prefix = "app.attachments", name = "enabled", havingValue = "true")
public class TelegramAttachmentPoller {
    private final TelegramAttachmentWorker worker;

    public TelegramAttachmentPoller(TelegramAttachmentWorker worker) {
        this.worker = worker;
    }

    @Scheduled(fixedDelayString = "${app.telegram.attachment-worker-delay-ms:5000}")
    public void processOne() {
        worker.processNext();
        worker.expireNextBatch();
    }
}
