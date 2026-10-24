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
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles({"test", "postgresql-validation"})
@EnabledIfEnvironmentVariable(named = "JOB_QUEUE_TEST_DB_URL", matches = "jdbc:postgresql:.*")
class ReminderPostgresTests {
    @Autowired ReminderService reminders;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void cleanReminders() {
        jdbc.update("delete from reminders");
    }

    @Test void concurrentRetriesWithTheSameRequestIdPersistOneReminderOnPostgres() throws Exception {
        var request = new CreateReminder(UUID.randomUUID(), "Resumo de teste",
            LocalDateTime.now(ZoneId.of("America/Sao_Paulo")).plusDays(2).withSecond(0).withNano(0), null);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<ReminderRecord>> calls = new ArrayList<>();
            for (int i = 0; i < 24; i++) calls.add(() -> reminders.create(request));
            var records = executor.invokeAll(calls).stream().map(future -> {
                try { return future.get(); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }).toList();
            assertThat(records).hasSize(24);
            assertThat(records).extracting(ReminderRecord::id).containsOnly(request.requestId());
            assertThat(jdbc.queryForObject("select count(*) from reminders", Integer.class)).isEqualTo(1);
        }
    }

    @Test void keepsTheNamedZoneAndScheduledInstantInPostgres() {
        var dueAt = LocalDateTime.now(ZoneId.of("America/Sao_Paulo")).plusDays(3).withSecond(0).withNano(0);
        var created = reminders.create(new CreateReminder(UUID.randomUUID(), "Consulta ficticia", dueAt, null));
        assertThat(created.dueAt()).isEqualTo(dueAt);
        assertThat(created.timeZone()).isEqualTo("America/Sao_Paulo");
        var saved = jdbc.queryForMap("select due_at, time_zone from reminders where id = ?", created.id());
        assertThat(((java.sql.Timestamp) saved.get("due_at")).toInstant())
            .isEqualTo(dueAt.atZone(ZoneId.of("America/Sao_Paulo")).toInstant());
        assertThat(saved.get("time_zone")).isEqualTo("America/Sao_Paulo");
    }
}
