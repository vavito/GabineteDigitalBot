package br.com.gabinetedigital.jobs;

import java.time.Duration;
import java.time.Instant;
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
class JobQueuePostgresTests {
    @Autowired JobQueueService queue;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void cleanQueue() {
        jdbc.update("delete from telegram_update_receipts");
        jdbc.update("delete from summary_runs");
        jdbc.update("delete from background_jobs");
    }

    @Test void postgresSkipLockedReservationsNeverHandOutOneJobTwice() throws Exception {
        int count = 32;
        for (int i = 0; i < count; i++) {
            queue.enqueue(new JobSubmission("TEST.POSTGRES", "{}", Instant.now().minusSeconds(1), 2));
        }

        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<JobRecord>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                var worker = "postgres-worker-" + i;
                calls.add(() -> {
                    for (int attempt = 0; attempt < 100; attempt++) {
                        var reserved = queue.reserveNext(worker, Duration.ofMinutes(1));
                        if (reserved.isPresent()) return reserved.get();
                        Thread.sleep(5);
                    }
                    throw new AssertionError("PostgreSQL nao disponibilizou um trabalho para " + worker);
                });
            }
            var records = executor.invokeAll(calls).stream().map(future -> {
                try { return future.get(); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }).toList();

            assertThat(records).hasSize(count);
            assertThat(records).extracting(JobRecord::id).doesNotHaveDuplicates();
        }
    }

    @Test void postgresTypedReservationLeavesOtherReadyJobTypesForTheirHandlers() {
        var unrelated = queue.enqueue(new JobSubmission("SUMMARY.DAILY", "{}", Instant.now().minusSeconds(1), 2));
        var target = queue.enqueue(new JobSubmission("TEST.POSTGRES", "{}", Instant.now().minusSeconds(1), 2));

        var reserved = queue.reserveNext("TEST.POSTGRES", "postgres-typed-worker", Duration.ofMinutes(1)).orElseThrow();

        assertThat(reserved.id()).isEqualTo(target.id());
        assertThat(queue.find(unrelated.id()).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
    }
}
