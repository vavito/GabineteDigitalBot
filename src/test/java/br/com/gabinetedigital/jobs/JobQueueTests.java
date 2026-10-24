package br.com.gabinetedigital.jobs;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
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
class JobQueueTests {
    @Autowired JobQueueService queue;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void cleanQueue() {
        jdbc.update("delete from telegram_update_receipts");
        jdbc.update("delete from background_jobs");
    }

    @Test void reservesOnceAndCompletesWithTheCurrentClaimToken() {
        var created = queue.enqueue(new JobSubmission("SUMMARY.DAILY", "{\"day\":\"test\"}",
            Instant.now().minusSeconds(1), 3));

        var claimed = queue.reserveNext("worker-1", Duration.ofMinutes(1)).orElseThrow();
        assertThat(claimed.id()).isEqualTo(created.id());
        assertThat(claimed.status()).isEqualTo(JobStatus.PROCESSING);
        assertThat(claimed.attemptCount()).isEqualTo(1);
        assertThat(claimed.claimToken()).isNotNull();
        assertThat(queue.reserveNext("worker-2", Duration.ofMinutes(1))).isEmpty();

        var completed = queue.complete(claimed.id(), claimed.claimToken());
        assertThat(completed.status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(completed.claimToken()).isNull();
        assertThatThrownBy(() -> queue.complete(claimed.id(), claimed.claimToken()))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test void typedWorkerLeavesOtherJobTypesForTheirOwnHandlers() {
        var document = queue.enqueue(new JobSubmission("DOCUMENT.EXTRACT", "{}", 2));
        var summary = queue.enqueue(new JobSubmission("SUMMARY.DAILY", "2026-10-24", 2));

        var reservedSummary = queue.reserveNext("SUMMARY.DAILY", "summary-worker", Duration.ofMinutes(1)).orElseThrow();
        assertThat(reservedSummary.id()).isEqualTo(summary.id());
        assertThat(reservedSummary.type()).isEqualTo("SUMMARY.DAILY");
        assertThat(queue.find(document.id()).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
        assertThat(queue.reserveNext("UNKNOWN.TYPE", "another-worker", Duration.ofMinutes(1))).isEmpty();
    }

    @Test void retriesUntilTheConfiguredAttemptLimit() {
        var job = queue.enqueue(new JobSubmission("REMINDER.SEND", "{}", 2));
        var first = queue.reserveNext("worker-retry", Duration.ofMinutes(1)).orElseThrow();
        var retry = queue.fail(first.id(), first.claimToken(), Duration.ofDays(1), "transient failure");
        assertThat(retry.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(retry.attemptCount()).isEqualTo(1);
        assertThat(retry.lastError()).isEqualTo("transient failure");
        assertThat(queue.reserveNext("worker-early", Duration.ofMinutes(1))).isEmpty();

        makeAvailableNow(job.id());
        var second = queue.reserveNext("worker-retry", Duration.ofMinutes(1)).orElseThrow();
        var failed = queue.fail(second.id(), second.claimToken(), Duration.ZERO, "permanent failure");
        assertThat(failed.status()).isEqualTo(JobStatus.FAILED);
        assertThat(failed.attemptCount()).isEqualTo(2);
        assertThat(queue.reserveNext("worker-final", Duration.ofMinutes(1))).isEmpty();
    }

    @Test void expiredLeaseIsRecoveredAndOldClaimCannotFinishTheNewAttempt() {
        var job = queue.enqueue(new JobSubmission("SUMMARY.DAILY", "{}", 3));
        var abandoned = queue.reserveNext("old-worker", Duration.ofMinutes(1)).orElseThrow();
        expireLease(job.id());

        var recovered = queue.reserveNext("new-worker", Duration.ofMinutes(1)).orElseThrow();
        assertThat(recovered.id()).isEqualTo(job.id());
        assertThat(recovered.attemptCount()).isEqualTo(2);
        assertThat(recovered.claimToken()).isNotEqualTo(abandoned.claimToken());
        assertThatThrownBy(() -> queue.complete(job.id(), abandoned.claimToken()))
            .isInstanceOf(IllegalStateException.class);
        assertThat(queue.complete(job.id(), recovered.claimToken()).status()).isEqualTo(JobStatus.COMPLETED);
    }

    @Test void expiredFinalAttemptIsMarkedFailedInsteadOfRequeued() {
        var job = queue.enqueue(new JobSubmission("DOCUMENT.EXTRACT", "{}", 1));
        var abandoned = queue.reserveNext("crashed-worker", Duration.ofMinutes(1)).orElseThrow();
        expireLease(job.id());

        assertThat(queue.reserveNext("recovery-worker", Duration.ofMinutes(1))).isEmpty();
        assertThat(queue.find(job.id()).orElseThrow().status()).isEqualTo(JobStatus.FAILED);
        assertThatThrownBy(() -> queue.complete(job.id(), abandoned.claimToken()))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test void concurrentWorkersReceiveDifferentJobs() throws Exception {
        int count = 24;
        for (int i = 0; i < count; i++) queue.enqueue(new JobSubmission("TEST.CONCURRENT", "{}", 2));
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<JobRecord>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                var worker = "worker-" + i;
                calls.add(() -> {
                    for (int attempt = 0; attempt < 100; attempt++) {
                        var reserved = queue.reserveNext(worker, Duration.ofMinutes(1));
                        if (reserved.isPresent()) return reserved.get();
                        Thread.sleep(5);
                    }
                    throw new AssertionError("Nenhum trabalho ficou disponivel para " + worker);
                });
            }
            var results = executor.invokeAll(calls).stream().map(future -> {
                try { return future.get(); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }).toList();
            assertThat(results).hasSize(count);
            assertThat(results).extracting(JobRecord::id).doesNotHaveDuplicates();
            assertThat(results).allSatisfy(job -> assertThat(job.status()).isEqualTo(JobStatus.PROCESSING));
        }
    }

    @Test void rejectsInvalidSubmissionsAndLeaseParameters() {
        assertThatThrownBy(() -> queue.enqueue(new JobSubmission(" bad type", "{}", 1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> queue.enqueue(new JobSubmission("VALID", "{}", 0)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> queue.reserveNext("worker", Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private void makeAvailableNow(UUID id) {
        jdbc.update("update background_jobs set available_at = ? where id = ?", Timestamp.from(Instant.now().minusSeconds(1)), id);
    }

    private void expireLease(UUID id) {
        jdbc.update("update background_jobs set locked_until = ? where id = ?", Timestamp.from(Instant.now().minusSeconds(1)), id);
    }
}
