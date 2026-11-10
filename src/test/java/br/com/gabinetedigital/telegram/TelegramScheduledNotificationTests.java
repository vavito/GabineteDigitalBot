package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.delivery.*;
import br.com.gabinetedigital.reminder.*;
import br.com.gabinetedigital.summary.*;
import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "spring.datasource.url=${NOTIFICATION_TEST_DB_URL:jdbc:h2:mem:notifications;MODE=PostgreSQL;DB_CLOSE_DELAY=-1}",
    "spring.datasource.driver-class-name=${NOTIFICATION_TEST_DB_DRIVER:org.h2.Driver}",
    "spring.datasource.username=${NOTIFICATION_TEST_DB_USERNAME:sa}",
    "spring.datasource.password=${NOTIFICATION_TEST_DB_PASSWORD:}",
    "app.telegram.enabled=true", "app.telegram.bot-token=fake_test_token",
    "app.telegram.allowed-user-id=123456789", "app.telegram.webhook-secret=test_secret",
    "app.telegram.notifications-enabled=false", "app.telegram.reminder-max-lateness=PT1H",
    "app.telegram.summary-max-lateness=PT6H"
})
@ActiveProfiles("test")
class TelegramScheduledNotificationTests {
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    @Autowired TelegramScheduledNotificationService notifications;
    @Autowired ReminderService reminders;
    @Autowired SummaryRunService summaries;
    @Autowired DeliveryService deliveries;
    @Autowired DeliveryDispatcher dispatcher;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired TelegramProperties telegram;
    @Autowired TelegramSummaryFormatter formatter;
    @Autowired br.com.gabinetedigital.integration.calendar.CalendarGateway calendar;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    @BeforeEach void clean() {
        jdbc.update("delete from telegram_scheduled_notifications");
        jdbc.update("delete from deliveries");
        jdbc.update("delete from reminders");
        jdbc.update("delete from summary_runs");
        jdbc.update("delete from telegram_update_receipts");
        jdbc.update("delete from background_jobs");
    }

    @Test void dueReminderIsQueuedOnceAndSurvivesReprocessingAfterDelivery() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        UUID id = reminder(now.minusSeconds(60));
        assertThat(notifications.enqueueDue(now)).isEqualTo(1);
        var queued = delivery(id);
        assertThat(queued.recipient()).isEqualTo("123456789");
        assertThat(queued.content()).contains("Lembrete", "Conferir agenda", "America/Sao_Paulo");
        var sent = dispatcher.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO).orElseThrow();
        assertThat(sent.id()).isEqualTo(queued.id());
        assertThat(sent.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(notifications.enqueueDue(now.plusSeconds(10))).isZero();
        var recreatedService = new TelegramScheduledNotificationService(jdbc, deliveries, telegram, mapper,
            formatter, calendar, Duration.ofHours(1), Duration.ofHours(6), Duration.ofMinutes(3), ZONE.getId());
        Integer replayCount = new org.springframework.transaction.support.TransactionTemplate(transactions)
            .execute(status -> recreatedService.enqueueDue(now.plusSeconds(10)));
        assertThat(replayCount).isZero();
        assertThat(dispatcher.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from deliveries", Integer.class)).isEqualTo(1);
    }

    @Test void futureAndCancelledRemindersAreNotQueuedAndExpiredReminderIsRecordedAsSkipped() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        reminder(now.plusSeconds(3600));
        UUID cancelled = reminder(now.minusSeconds(30));
        reminders.cancel(cancelled);
        UUID expired = reminder(now.minusSeconds(3600));
        assertThat(notifications.enqueueDue(now)).isEqualTo(1);
        assertThat(receiptStatus(expired)).isEqualTo("SKIPPED");
        assertThat(jdbc.queryForObject("select count(*) from deliveries", Integer.class)).isZero();
        assertThat(notifications.enqueueDue(now)).isZero();
    }

    @Test void cancellationAlsoCancelsQueuedDeliveryButCannotRecallAnInFlightSend() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        UUID id = reminder(now.minusSeconds(30));
        notifications.enqueueDue(now);
        reminders.cancel(id);
        assertThat(delivery(id).status()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(dispatcher.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO)).isEmpty();
        UUID inFlight = reminder(now.minusSeconds(20));
        notifications.enqueueDue(now);
        deliveries.claimNext("TELEGRAM", Duration.ofMinutes(1)).orElseThrow();
        assertThatThrownBy(() -> reminders.cancel(inFlight)).isInstanceOf(IllegalStateException.class);
        assertThat(reminders.find(inFlight).orElseThrow().status()).isEqualTo(ReminderStatus.SCHEDULED);
    }

    @Test void aNotificationThatExpiresWhileBackendIsDownIsNotSentAfterRestart() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        UUID id = reminder(now.minusSeconds(60));
        notifications.enqueueDue(now);
        jdbc.update("update deliveries set expires_at = ? where id = ?",
            Timestamp.from(now.minusSeconds(1)), delivery(id).id());
        assertThat(dispatcher.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO)).isEmpty();
        assertThat(delivery(id).status()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(delivery(id).lastError()).contains("expirada");
        assertThat(notifications.enqueueDue(now)).isZero();
    }

    @Test void safeTransportFailureRetriesTheSameDeliveryAndUncertainOutcomeDoesNotResend() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        UUID id = reminder(now.minusSeconds(60));
        notifications.enqueueDue(now);
        var temporary = new DeliveryDispatcher(deliveries, message -> {
            throw new DeliveryFailure(DeliveryFailure.Certainty.RETRYABLE, "Falha antes do envio.");
        });
        assertThat(temporary.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO).orElseThrow().status())
            .isEqualTo(DeliveryStatus.PENDING);
        assertThat(notifications.enqueueDue(now)).isZero();
        assertThat(dispatcher.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO).orElseThrow().id())
            .isEqualTo(delivery(id).id());
        UUID uncertainId = reminder(now.minusSeconds(50));
        notifications.enqueueDue(now);
        var uncertain = new DeliveryDispatcher(deliveries, message -> {
            throw new DeliveryFailure(DeliveryFailure.Certainty.UNCERTAIN, "Timeout apos envio.");
        });
        assertThat(uncertain.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO).orElseThrow().status())
            .isEqualTo(DeliveryStatus.UNKNOWN);
        assertThat(notifications.enqueueDue(now)).isZero();
        assertThat(dispatcher.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO)).isEmpty();
        assertThat(delivery(uncertainId).attemptCount()).isEqualTo(1);
    }

    @Test void readySummaryIsFormattedWithUnavailableSourcesAndOldSummaryIsSkipped() {
        LocalDate today = LocalDate.now(ZONE);
        UUID ready = summary(today, snapshot(today));
        UUID old = summary(today.minusDays(1), snapshot(today.minusDays(1)));
        Instant eight = today.atTime(8, 0).atZone(ZONE).toInstant();
        assertThat(notifications.enqueueDue(eight)).isEqualTo(2);
        var message = delivery(ready);
        assertThat(message.content()).contains("Resumo diário", "Revisar contrato", "Gmail: não conectada", "Google Agenda: falha");
        assertThat(message.expiresAt()).isEqualTo(today.atTime(12, 0).atZone(ZONE).toInstant());
        assertThat(receiptStatus(old)).isEqualTo("SKIPPED");
        assertThat(notifications.enqueueDue(eight)).isZero();
    }

    @Test void corruptSummaryDoesNotRollbackDueRemindersAndIsRecordedForInvestigation() {
        LocalDate today = LocalDate.now(ZONE);
        UUID invalid = summary(today, "not-json");
        Instant eight = today.atTime(8, 0).atZone(ZONE).toInstant();
        UUID id = reminder(eight.minusSeconds(30));
        assertThat(notifications.enqueueDue(eight)).isEqualTo(2);
        assertThat(receiptStatus(invalid)).isEqualTo("FAILED");
        assertThat(delivery(id).status()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(notifications.enqueueDue(eight)).isZero();
    }

    @Test void concurrentPollersProduceOneReceiptAndDeliveryPerReminder() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        UUID id = reminder(now.minusSeconds(30));
        try (var pool = Executors.newFixedThreadPool(8)) {
            var calls = new ArrayList<Callable<Integer>>();
            for (int i = 0; i < 24; i++) calls.add(() -> notifications.enqueueDue(now));
            for (var result : pool.invokeAll(calls)) result.get();
        }
        assertThat(jdbc.queryForObject("select count(*) from telegram_scheduled_notifications", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from deliveries", Integer.class)).isEqualTo(1);
        assertThat(delivery(id).recipient()).isEqualTo("123456789");
    }

    private UUID reminder(Instant dueAt) {
        UUID id = UUID.randomUUID();
        reminders.create(new CreateReminder(id, "Conferir agenda", LocalDateTime.now(ZONE).plusDays(1), ZONE.getId()));
        jdbc.update("update reminders set due_at = ?, due_at_local = ? where id = ?", Timestamp.from(dueAt),
            Timestamp.valueOf(dueAt.atZone(ZONE).toLocalDateTime()), id);
        return id;
    }

    private UUID summary(LocalDate date, String snapshot) {
        var run = summaries.scheduleDate(date);
        jdbc.update("update summary_runs set status = 'COMPLETED', snapshot_json = ?, completed_at = ? where id = ?",
            snapshot, Timestamp.from(Instant.now()), run.id());
        return run.id();
    }

    private String snapshot(LocalDate date) {
        return mapper.writeValueAsString(new SummarySnapshot(new SummaryRequest(date, ZONE), Instant.now(), List.of(
            SummarySourceResult.available(SummarySourceId.TASKS,
                List.of(new SummaryItem("fake-task", "Revisar contrato", "Prioridade alta", null)), "Consulta concluida.", false),
            SummarySourceResult.disconnected(SummarySourceId.GMAIL, "Nao conectado."),
            SummarySourceResult.error(SummarySourceId.GOOGLE_CALENDAR, "Falha temporaria."))));
    }

    private DeliveryRecord delivery(UUID sourceId) {
        UUID deliveryId = jdbc.queryForObject("select delivery_id from telegram_scheduled_notifications where source_id = ?",
            UUID.class, sourceId);
        return deliveries.find(deliveryId).orElseThrow();
    }

    private String receiptStatus(UUID sourceId) {
        return jdbc.queryForObject("select status from telegram_scheduled_notifications where source_id = ?", String.class, sourceId);
    }
}
