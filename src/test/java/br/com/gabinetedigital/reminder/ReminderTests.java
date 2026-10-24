package br.com.gabinetedigital.reminder;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class ReminderTests {
    @Autowired ReminderService reminders;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void cleanReminders() {
        jdbc.update("delete from reminders");
    }

    @Test void savesLocalTimeAndNamedDefaultZoneAsAnUnambiguousInstant() {
        var dueAt = LocalDateTime.now(ZoneId.of("America/Sao_Paulo")).plusDays(2).withSecond(0).withNano(0);
        var created = reminders.create(new CreateReminder(UUID.randomUUID(), "Conferir agenda", dueAt, null));

        assertThat(created.dueAt()).isEqualTo(dueAt);
        assertThat(created.timeZone()).isEqualTo("America/Sao_Paulo");
        assertThat(created.status()).isEqualTo(ReminderStatus.SCHEDULED);
        var storedInstant = jdbc.queryForObject("select due_at from reminders where id = ?", java.sql.Timestamp.class,
            created.id()).toInstant();
        assertThat(storedInstant).isEqualTo(dueAt.atZone(ZoneId.of("America/Sao_Paulo")).toInstant());
    }

    @Test void acceptsAnExplicitZoneAndRejectsLocalTimesMissingDuringDaylightSavingGaps() {
        var dueAt = LocalDateTime.now(ZoneId.of("UTC")).plusDays(2).withSecond(0).withNano(0);
        var created = reminders.create(new CreateReminder(UUID.randomUUID(), "Lembrete em UTC", dueAt, "UTC"));
        assertThat(created.timeZone()).isEqualTo("UTC");

        var nonexistentLocalTime = new CreateReminder(UUID.randomUUID(), "Horario inexistente",
            LocalDateTime.of(2026, 3, 8, 2, 30), "America/New_York");
        assertThatThrownBy(() -> reminders.create(nonexistentLocalTime))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("nao existe");
    }

    @Test void requestIdIsIdempotentAndCannotBeReusedForDifferentReminderDetails() {
        var request = futureReminder(UUID.randomUUID(), "Pagar conta");
        var first = reminders.create(request);
        assertThat(reminders.create(request).id()).isEqualTo(first.id());
        assertThat(jdbc.queryForObject("select count(*) from reminders", Integer.class)).isEqualTo(1);

        var conflicting = new CreateReminder(request.requestId(), "Outro texto", request.dueAt(), request.timeZone());
        assertThatThrownBy(() -> reminders.create(conflicting))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Identificador");
    }

    @Test void canListByStatusAndCancelIdempotently() {
        var first = reminders.create(futureReminder(UUID.randomUUID(), "Reuniao ficticia"));
        reminders.create(futureReminder(UUID.randomUUID(), "Ligar para fornecedor"));

        var cancelled = reminders.cancel(first.id());
        assertThat(cancelled.status()).isEqualTo(ReminderStatus.CANCELLED);
        assertThat(reminders.cancel(first.id()).status()).isEqualTo(ReminderStatus.CANCELLED);
        assertThat(reminders.list(ReminderStatus.SCHEDULED, 0)).hasSize(1);
        assertThat(reminders.list(ReminderStatus.CANCELLED, 0)).extracting(ReminderRecord::id).contains(first.id());
        assertThat(reminders.find(first.id())).contains(cancelled);
    }

    @Test void rejectsInvalidZonePastTimeAndUnboundedPage() {
        var invalidZone = new CreateReminder(UUID.randomUUID(), "Texto", LocalDateTime.now().plusDays(1), "Mars/Olympus");
        assertThatThrownBy(() -> reminders.create(invalidZone)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reminders.create(new CreateReminder(UUID.randomUUID(), "Texto",
            LocalDateTime.of(2020, 1, 1, 0, 0), "UTC"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reminders.list(ReminderStatus.SCHEDULED, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void concurrentRetriesWithTheSameRequestIdCreateOneReminder() throws Exception {
        int count = 24;
        var request = futureReminder(UUID.randomUUID(), "Mesmo lembrete");
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<ReminderRecord>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) calls.add(() -> reminders.create(request));
            var records = executor.invokeAll(calls).stream().map(future -> {
                try { return future.get(); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }).toList();
            assertThat(records).hasSize(count);
            assertThat(records).extracting(ReminderRecord::id).containsOnly(request.requestId());
            assertThat(jdbc.queryForObject("select count(*) from reminders", Integer.class)).isEqualTo(1);
        }
    }

    private CreateReminder futureReminder(UUID id, String text) {
        var dueAt = LocalDateTime.now(ZoneId.of("America/Sao_Paulo")).plusDays(2).withSecond(0).withNano(0);
        return new CreateReminder(id, text, dueAt, null);
    }
}
