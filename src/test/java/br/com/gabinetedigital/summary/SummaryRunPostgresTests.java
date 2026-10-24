package br.com.gabinetedigital.summary;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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
class SummaryRunPostgresTests {
    @Autowired SummaryRunService runs;
    @Autowired SummarySourcesService sources;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void cleanRunsAndJobs() {
        jdbc.update("delete from telegram_update_receipts");
        jdbc.update("delete from summary_runs");
        jdbc.update("delete from background_jobs");
    }

    @Test void concurrentCallsOnPostgresPersistOneRunAndOneJob() throws Exception {
        int count = 24;
        LocalDate date = LocalDate.now(SummaryRunService.TIME_ZONE).plusDays(3);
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
            assertThat(jdbc.queryForObject("select count(*) from background_jobs where job_type = 'SUMMARY.DAILY'",
                Integer.class)).isEqualTo(1);
        }
    }

    @Test void localSummarySourcesQueryPostgresAndReportEmptyTablesAsAvailable() {
        var snapshot = sources.collect(new SummaryRequest(
            LocalDate.now(SummaryRunService.TIME_ZONE), SummaryRunService.TIME_ZONE));

        assertThat(snapshot.sources()).filteredOn(result -> result.source() == SummarySourceId.TASKS
            || result.source() == SummarySourceId.REMINDERS || result.source() == SummarySourceId.EXPENSES)
            .hasSize(3).allSatisfy(result -> {
                assertThat(result.status()).isEqualTo(SummarySourceStatus.AVAILABLE);
                assertThat(result.items()).isEmpty();
                assertThat(result.simulated()).isFalse();
            });
    }
}
