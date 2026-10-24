package br.com.gabinetedigital.summary;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
class LocalSummarySourcesTests {
    private static final LocalDate DAY = LocalDate.of(2026, 10, 24);
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

    @Autowired SummarySourcesService sources;
    @Autowired JdbcTemplate jdbc;

    @Test void readsPendingTasksExpensesAndOnlyScheduledRemindersForTheRequestedDate() {
        UUID businessId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID completedTaskId = UUID.randomUUID();
        UUID expenseId = UUID.randomUUID();
        UUID reminderId = UUID.randomUUID();
        UUID cancelledReminderId = UUID.randomUUID();
        Instant dueAt = DAY.atTime(14, 0).atZone(ZONE).toInstant();

        jdbc.update("insert into businesses (id, version, name, normalized_name, financial_context) values (?, 0, ?, ?, 'OFFICE')",
            businessId, "Escritório", "escritorio");
        jdbc.update("insert into tasks (id, version, business_id, description, priority, status, due_at) values (?, 0, ?, ?, 'HIGH', 'PENDING', ?)",
            taskId, businessId, "Protocolar contrato", Timestamp.from(dueAt));
        jdbc.update("insert into tasks (id, version, business_id, description, priority, status, due_at) values (?, 0, ?, ?, 'LOW', 'COMPLETED', ?)",
            completedTaskId, businessId, "Tarefa concluída", Timestamp.from(dueAt));
        jdbc.update("""
            insert into expenses (id, version, business_id, amount, currency, occurred_on, category, description, payer)
            values (?, 0, ?, ?, 'BRL', ?, 'Material', 'Papelaria', 'Cliente')
            """, expenseId, businessId, new BigDecimal("42.50"), Date.valueOf(DAY));
        jdbc.update("""
            insert into reminders (id, description, due_at_local, time_zone, due_at, status, created_at, updated_at)
            values (?, 'Reunião com cliente', ?, ?, ?, 'SCHEDULED', ?, ?)
            """, reminderId, DAY.atTime(14, 0), ZONE.getId(), Timestamp.from(dueAt),
            Timestamp.from(dueAt), Timestamp.from(dueAt));
        jdbc.update("""
            insert into reminders (id, description, due_at_local, time_zone, due_at, status, created_at, updated_at)
            values (?, 'Lembrete cancelado', ?, ?, ?, 'CANCELLED', ?, ?)
            """, cancelledReminderId, DAY.atTime(15, 0), ZONE.getId(), Timestamp.from(dueAt.plusSeconds(3600)),
            Timestamp.from(dueAt), Timestamp.from(dueAt));

        var results = sources.collect(new SummaryRequest(DAY, ZONE)).sources();
        var tasks = results.stream().filter(result -> result.source() == SummarySourceId.TASKS).findFirst().orElseThrow();
        var expenses = results.stream().filter(result -> result.source() == SummarySourceId.EXPENSES).findFirst().orElseThrow();
        var reminders = results.stream().filter(result -> result.source() == SummarySourceId.REMINDERS).findFirst().orElseThrow();

        assertThat(tasks.status()).isEqualTo(SummarySourceStatus.AVAILABLE);
        assertThat(tasks.items()).extracting(SummaryItem::id).contains(taskId.toString()).doesNotContain(completedTaskId.toString());
        assertThat(tasks.items()).filteredOn(item -> item.id().equals(taskId.toString())).singleElement()
            .satisfies(item -> assertThat(item.detail()).contains("HIGH", "Escritório"));
        assertThat(expenses.status()).isEqualTo(SummarySourceStatus.AVAILABLE);
        assertThat(expenses.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(expenseId.toString());
            assertThat(item.detail()).contains("BRL 42.50", "Material", "Escritório", "Cliente");
        });
        assertThat(reminders.status()).isEqualTo(SummarySourceStatus.AVAILABLE);
        assertThat(reminders.items()).extracting(SummaryItem::id).containsExactly(reminderId.toString());
        assertThat(reminders.items().getFirst().detail()).contains("2026-10-24T14:00");
        assertThat(results.stream().filter(result -> result.source() == SummarySourceId.GMAIL).findFirst().orElseThrow().status())
            .isEqualTo(SummarySourceStatus.DISCONNECTED);
    }
}
