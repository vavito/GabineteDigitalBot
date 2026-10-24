package br.com.gabinetedigital.telegram;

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
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "app.telegram.enabled=true",
    "app.telegram.worker-enabled=false",
    "app.telegram.send-enabled=false",
    "app.telegram.bot-token=test_bot_token",
    "app.telegram.allowed-user-id=123456789",
    "app.telegram.webhook-secret=unit_test_secret"
})
@ActiveProfiles({"test", "postgresql-validation"})
@EnabledIfEnvironmentVariable(named = "JOB_QUEUE_TEST_DB_URL", matches = "jdbc:postgresql:.*")
class TelegramWebhookPostgresTests {
    private static final String SECRET = "unit_test_secret";

    @Autowired TelegramWebhookService webhook;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;

    @BeforeEach
    void cleanIngress() {
        jdbc.update("delete from telegram_update_receipts");
        jdbc.update("delete from summary_runs");
        jdbc.update("delete from background_jobs");
    }

    @Test
    void concurrentTelegramRetriesCreateOneReceiptAndOneJob() throws Exception {
        int deliveries = 24;
        var update = objectMapper.readTree("""
            {"update_id":880001,"message":{"message_id":42,"from":{"id":123456789,"is_bot":false},
             "chat":{"id":123456789,"type":"private"},"text":"Registrar despesa"}}
            """);

        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<TelegramIngressResult>> calls = new ArrayList<>();
            for (int i = 0; i < deliveries; i++) calls.add(() -> webhook.accept(SECRET, update));
            var results = executor.invokeAll(calls).stream().map(future -> {
                try { return future.get(); }
                catch (Exception failure) { throw new RuntimeException(failure); }
            }).toList();

            assertThat(results).hasSize(deliveries);
            assertThat(results).filteredOn(result -> result.status() == TelegramIngressStatus.QUEUED).hasSize(1);
            assertThat(results).filteredOn(result -> result.status() == TelegramIngressStatus.DUPLICATE)
                .hasSize(deliveries - 1);
            assertThat(results).extracting(TelegramIngressResult::jobId).doesNotContainNull()
                .containsOnly(results.getFirst().jobId());
            assertThat(jdbc.queryForObject("select count(*) from telegram_update_receipts", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from background_jobs where job_type = ?",
                Integer.class, TelegramWebhookService.JOB_TYPE)).isEqualTo(1);
        }
    }
}
