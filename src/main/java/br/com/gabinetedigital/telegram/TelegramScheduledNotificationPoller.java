package br.com.gabinetedigital.telegram;

import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "app.telegram", name = {"enabled", "send-enabled", "notifications-enabled"}, havingValue = "true")
public class TelegramScheduledNotificationPoller {
    private final TelegramScheduledNotificationService notifications;

    public TelegramScheduledNotificationPoller(TelegramScheduledNotificationService notifications) {
        this.notifications = notifications;
    }

    @Scheduled(fixedDelayString = "${app.telegram.notification-delay-ms:5000}")
    public void enqueueDue() {
        notifications.enqueueDue(Instant.now());
    }

    @Scheduled(fixedDelayString = "${app.telegram.calendar-reminder-poll-delay-ms:60000}")
    public void enqueueUpcomingCalendarEvents() {
        notifications.enqueueUpcomingCalendarEvents(Instant.now());
    }
}
