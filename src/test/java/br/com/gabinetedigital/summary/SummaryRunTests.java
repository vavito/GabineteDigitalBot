package br.com.gabinetedigital.summary;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class SummaryRunTests {
    @Autowired SummaryRunService runs;
    @Autowired DailySummaryWorker worker;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void cleanRunsAndJobs() {
        jdbc.update("delete from telegram_update_receipts");
        jdbc.update("delete from summary_runs");
        jdbc.update("delete from background_jobs");
    }

    @Test void schedulesOneJobForTheLocalDateAtSevenInSaoPaulo() {
        var first = runs.scheduleCurrentDate(Instant.parse("2026-10-23T12:00:00Z"));
        var repeated = runs.scheduleCurrentDate(Instant.parse("2026-10-23T16:00:00Z"));

        assertThat(first.id()).isEqualTo(repeated.id());
        assertThat(first.summaryDate()).isEqualTo(LocalDate.of(2026, 10, 23));
        assertThat(first.timeZone()).isEqualTo("America/Sao_Paulo");
        assertThat(first.status()).isEqualTo(SummaryRunStatus.QUEUED);
        var availableAt = jdbc.queryForObject("select available_at from background_jobs where id = ?",
            Timestamp.class, first.jobId()).toInstant();
        assertThat(availableAt).isEqualTo(LocalDate.of(2026, 10, 23).atTime(LocalTime.of(7, 0))
            .atZone(SummaryRunService.TIME_ZONE).toInstant());
        assertThat(jdbc.queryForObject("select count(*) from summary_runs", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from background_jobs", Integer.class)).isEqualTo(1);
    }

    @Test void reschedulesUntouchedSixOClockJobsWithoutChangingRetries() {
        var date = LocalDate.now(SummaryRunService.TIME_ZONE).plusDays(1);
        var run = runs.scheduleDate(date);
        var oldTime = Timestamp.from(date.atTime(6, 0).atZone(SummaryRunService.TIME_ZONE).toInstant());
        var expectedTime = Timestamp.from(date.atTime(7, 0).atZone(SummaryRunService.TIME_ZONE).toInstant());
        jdbc.update("update background_jobs set available_at = ? where id = ?", oldTime, run.jobId());
        runs.scheduleDate(date);
        assertThat(jdbc.queryForObject("select available_at from background_jobs where id = ?",
            Timestamp.class, run.jobId())).isEqualTo(expectedTime);

        jdbc.update("update background_jobs set available_at = ?, attempt_count = 1 where id = ?", oldTime, run.jobId());
        runs.scheduleDate(date);
        assertThat(jdbc.queryForObject("select available_at from background_jobs where id = ?",
            Timestamp.class, run.jobId())).isEqualTo(oldTime);
    }

    @Test void convertsUtcMidnightUsingTheConfiguredLocalDate() {
        var beforeLocalMidnight = runs.scheduleCurrentDate(Instant.parse("2026-10-24T02:59:59Z"));
        var afterLocalMidnight = runs.scheduleCurrentDate(Instant.parse("2026-10-24T03:00:00Z"));

        assertThat(beforeLocalMidnight.summaryDate()).isEqualTo(LocalDate.of(2026, 10, 23));
        assertThat(afterLocalMidnight.summaryDate()).isEqualTo(LocalDate.of(2026, 10, 24));
        assertThat(jdbc.queryForObject("select count(*) from summary_runs", Integer.class)).isEqualTo(2);
    }

    @Test void summaryWorkerPersistsTheSourceStatusesAndCompletesItsTypedJob() {
        LocalDate yesterday = LocalDate.now(SummaryRunService.TIME_ZONE).minusDays(1);
        var run = runs.scheduleDate(yesterday);
        jdbc.update("update background_jobs set available_at = ? where id = ?",
            Timestamp.from(Instant.now().minusSeconds(1)), run.jobId());

        var completed = worker.processNext().orElseThrow();

        assertThat(completed.id()).isEqualTo(run.id());
        assertThat(completed.status()).isEqualTo(SummaryRunStatus.COMPLETED);
        assertThat(completed.completedAt()).isNotNull();
        assertThat(completed.snapshotJson()).contains("America/Sao_Paulo", "GOOGLE_CALENDAR", "DISCONNECTED");
        assertThat(jdbc.queryForObject("select status from background_jobs where id = ?", String.class, run.jobId()))
            .isEqualTo("COMPLETED");
    }

    @Test void concurrentScheduleCallsCreateOneRunAndOneQueueItem() throws Exception {
        int count = 24;
        LocalDate date = LocalDate.now(SummaryRunService.TIME_ZONE).plusDays(2);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<SummaryRunRecord>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) calls.add(() -> runs.scheduleDate(date));
            var records = executor.invokeAll(calls).stream().map(future -> {
                try { return future.get(); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }).toList();
            assertThat(records).hasSize(count);
            assertThat(records).extracting(SummaryRunRecord::id).containsOnly(records.getFirst().id());
            assertThat(jdbc.queryForObject("select count(*) from summary_runs", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from background_jobs", Integer.class)).isEqualTo(1);
        }
    }
}
