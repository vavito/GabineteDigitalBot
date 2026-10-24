package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.delivery.DeliveryDispatcher;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends only Telegram deliveries and remains disabled until explicitly enabled. */
@Component
@ConditionalOnProperty(prefix = "app.telegram", name = {"enabled", "send-enabled"}, havingValue = "true")
public class TelegramDeliveryPoller {
    private static final Duration LEASE = Duration.ofSeconds(45);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);

    private final DeliveryDispatcher dispatcher;

    public TelegramDeliveryPoller(DeliveryDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Scheduled(fixedDelayString = "${app.telegram.send-delay-ms:1000}")
    public void sendOne() {
        dispatcher.dispatchNext("TELEGRAM", LEASE, RETRY_DELAY);
    }
}
