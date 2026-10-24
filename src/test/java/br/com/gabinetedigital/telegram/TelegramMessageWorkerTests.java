package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.delivery.DeliveryDispatcher;
import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobSubmission;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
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
@ActiveProfiles("test")
class TelegramMessageWorkerTests {
    private static final long ALLOWED_USER = 123456789L;
    private static final AtomicLong UPDATE_IDS = new AtomicLong(Instant.now().toEpochMilli());

    @Autowired TelegramWebhookService webhook;
    @Autowired TelegramMessageWorker worker;
    @Autowired JobQueueService jobs;
    @Autowired DeliveryService deliveries;
    @Autowired DeliveryDispatcher dispatcher;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired ApplicationContext applicationContext;

    @BeforeEach
    void clearTelegramWork() {
        jdbc.update("delete from telegram_update_receipts");
        jdbc.update("delete from background_jobs where job_type = ?", TelegramWebhookService.JOB_TYPE);
    }

    @Test
    void queuedMessageRunsThroughAssistantAndCreatesReplyWithoutSendingIt() throws Exception {
        long updateId = UPDATE_IDS.incrementAndGet();
        var accepted = webhook.accept("unit_test_secret", update(updateId, "tarefas"));
        assertThat(accepted.status()).isEqualTo(TelegramIngressStatus.QUEUED);

        var processedOption = worker.processNext();
        assertThat(processedOption).as("job status/error: %s", jdbc.queryForMap(
            "select status, last_error from background_jobs where id = ?", accepted.jobId())).isPresent();
        var processed = processedOption.orElseThrow();
        var job = jobs.find(accepted.jobId()).orElseThrow();
        var reply = deliveries.find(processed.deliveryId()).orElseThrow();

        assertThat(job.status().name()).isEqualTo("COMPLETED");
        assertThat(reply.channel()).isEqualTo("TELEGRAM");
        assertThat(reply.recipient()).isEqualTo(Long.toString(ALLOWED_USER));
        assertThat(reply.status().name()).isEqualTo("PENDING");
        assertThat(reply.content()).contains("simulado");
        assertThat(processed.assistantStatus()).isEqualTo("COMPLETED");
        assertThat(applicationContext.containsBean("telegramDeliveryPoller")).isFalse();
        assertThat(applicationContext.containsBean("telegramMessagePoller")).isFalse();
    }

    @Test
    void replayedJobReusesAssistantRequestAndDeliveryAndChannelSenderLeavesOtherChannelsAlone() throws Exception {
        long updateId = UPDATE_IDS.incrementAndGet();
        var accepted = webhook.accept("unit_test_secret", update(updateId, "tarefas"));
        assertThat(accepted.status()).isEqualTo(TelegramIngressStatus.QUEUED);
        var firstOption = worker.processNext();
        assertThat(firstOption).as("job status/error: %s", jdbc.queryForMap(
            "select status, last_error from background_jobs where id = ?", accepted.jobId())).isPresent();
        var first = firstOption.orElseThrow();

        var incoming = new TelegramIncomingMessage(updateId, ALLOWED_USER, ALLOWED_USER, 42, "tarefas");
        jobs.enqueue(new JobSubmission(TelegramWebhookService.JOB_TYPE,
            objectMapper.writeValueAsString(incoming), 3));
        var replay = worker.processNext().orElseThrow();

        deliveries.create(new DeliverySubmission("test:email:" + updateId, "EMAIL", "test@example.com", "Email de teste", 3));
        var sent = dispatcher.dispatchNext("TELEGRAM", Duration.ofMinutes(1), Duration.ZERO).orElseThrow();
        var email = jdbc.queryForObject("select status from deliveries where idempotency_key = ?",
            String.class, "test:email:" + updateId);

        assertThat(first.deliveryId()).isEqualTo(replay.deliveryId());
        assertThat(replay.assistantRequestId()).isEqualTo(first.assistantRequestId());
        assertThat(jdbc.queryForObject("select count(*) from deliveries where idempotency_key = ?",
            Integer.class, "telegram:assistant:update:" + updateId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from assistant_requests where id = ?",
            Integer.class, first.assistantRequestId())).isEqualTo(1);
        assertThat(jobs.find(accepted.jobId()).orElseThrow().status().name()).isEqualTo("COMPLETED");
        assertThat(sent.status().name()).isEqualTo("SENT");
        assertThat(sent.providerMessageId()).startsWith("simulated-");
        assertThat(email).isEqualTo("PENDING");
    }

    private static tools.jackson.databind.JsonNode update(long updateId, String text) throws Exception {
        return new ObjectMapper().readTree("""
            {"update_id":%d,"message":{"message_id":42,"from":{"id":123456789,"is_bot":false},
             "chat":{"id":123456789,"type":"private"},"text":"%s"}}
            """.formatted(updateId, text));
    }
}
