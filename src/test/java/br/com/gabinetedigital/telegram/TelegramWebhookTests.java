package br.com.gabinetedigital.telegram;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import br.com.gabinetedigital.approval.PendingActionStatus;
import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.task.CreateTask;
import br.com.gabinetedigital.task.Priority;
import br.com.gabinetedigital.task.TaskRepository;
import br.com.gabinetedigital.task.TaskService;
import br.com.gabinetedigital.task.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.telegram.enabled=true",
    "app.telegram.worker-enabled=false",
    "app.telegram.send-enabled=false",
    "app.telegram.bot-token=test_bot_token",
    "app.telegram.allowed-user-id=123456789",
    "app.telegram.webhook-secret=unit_test_secret"
})
@ActiveProfiles("test")
class TelegramWebhookTests {
    private static final String SECRET = "unit_test_secret";
    private static final long ALLOWED_USER = 123456789L;

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired TelegramMessageWorker messageWorker;
    @Autowired TelegramApprovalCallbackWorker approvalWorker;
    @Autowired TaskService tasks;
    @Autowired TaskRepository taskRepository;
    @Autowired DeliveryService deliveries;
    @Autowired ObjectMapper objectMapper;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void cleanIngress() {
        jdbc.update("delete from pending_actions");
        jdbc.update("delete from telegram_update_receipts");
        jdbc.update("delete from summary_runs");
        jdbc.update("delete from background_jobs");
    }

    @Test
    void taskCompletionRequiresTelegramButtonAndExecutesOnlyAfterAuthorizedCallback() throws Exception {
        UUID taskId = UUID.randomUUID();
        tasks.create(new CreateTask(taskId, null, "Revisar contrato", Priority.MEDIUM, null));
        long messageUpdateId = System.currentTimeMillis();

        var incoming = post(SECRET, update(messageUpdateId, ALLOWED_USER, ALLOWED_USER, "private", "concluir " + taskId));
        var processed = messageWorker.processNext().orElseThrow();

        assertThat(incoming.body()).contains("QUEUED");
        assertThat(taskRepository.findById(taskId).orElseThrow().status).isEqualTo(TaskStatus.PENDING);
        var approvalMessage = deliveries.find(processed.deliveryId()).orElseThrow();
        assertThat(approvalMessage.content()).contains("Concluir tarefa", "Revisar contrato");
        assertThat(approvalMessage.replyMarkupJson()).contains("Aprovar", "Cancelar", "callback_data");
        String callbackData = objectMapper.readTree(approvalMessage.replyMarkupJson())
            .path("inline_keyboard").path(0).path(0).path("callback_data").asString();
        UUID actionId = UUID.fromString(callbackData.substring(3));
        assertThat(callbackData).isEqualTo("ap:" + actionId);
        long callbackUpdateId = messageUpdateId + 1_000_000;

        var callback = post(SECRET, approvalCallbackUpdate(callbackUpdateId, ALLOWED_USER, ALLOWED_USER,
            "callback-" + callbackUpdateId, "ap:" + actionId));
        assertThat(callback.body()).contains("QUEUED_APPROVAL_CALLBACK");
        assertThat(approvalWorker.processNext()).isTrue();

        assertThat(taskRepository.findById(taskId).orElseThrow().status).isEqualTo(TaskStatus.COMPLETED);
        assertThat(jdbc.queryForObject("select status from pending_actions where id = ?", String.class, actionId))
            .isEqualTo(PendingActionStatus.EXECUTED.name());
        assertThat(jdbc.queryForObject("select count(*) from deliveries where idempotency_key = ?", Integer.class,
            "telegram:approval-result:" + callbackUpdateId)).isEqualTo(1);
        assertThat(post(SECRET, approvalCallbackUpdate(callbackUpdateId, ALLOWED_USER, ALLOWED_USER,
            "callback-" + callbackUpdateId, "ap:" + actionId)).body()).contains("DUPLICATE");
        assertThat(approvalWorker.processNext()).isFalse();
    }

    @Test
    void authorizedPrivateTextIsPersistedAsAJobBeforeAcknowledgement() throws Exception {
        var response = post(SECRET, update(901, ALLOWED_USER, ALLOWED_USER, "private", "Marcar reunião"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("QUEUED").contains("\"updateId\":901").contains("jobId");
        assertThat(jdbc.queryForObject("select count(*) from telegram_update_receipts", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from background_jobs where job_type = ?",
            Integer.class, TelegramWebhookService.JOB_TYPE)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select payload from background_jobs where job_type = ?",
            String.class, TelegramWebhookService.JOB_TYPE)).contains("Marcar reunião", "123456789");
    }

    @Test
    void repeatedDeliveryReturnsTheExistingJobWithoutDuplicatingIt() throws Exception {
        String body = update(902, ALLOWED_USER, ALLOWED_USER, "private", "Criar tarefa");

        var first = post(SECRET, body);
        var retry = post(SECRET, body);

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(retry.body()).contains("DUPLICATE");
        assertThat(retry.body()).contains(first.body().substring(first.body().indexOf("\"jobId\"")));
        assertThat(jdbc.queryForObject("select count(*) from telegram_update_receipts", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from background_jobs where job_type = ?",
            Integer.class, TelegramWebhookService.JOB_TYPE)).isEqualTo(1);
    }

    @Test
    void sameUpdateIdWithDifferentTextIsNotReprocessed() throws Exception {
        post(SECRET, update(903, ALLOWED_USER, ALLOWED_USER, "private", "Texto original"));

        var conflictingReplay = post(SECRET, update(903, ALLOWED_USER, ALLOWED_USER, "private", "Outro texto"));

        assertThat(conflictingReplay.statusCode()).isEqualTo(200);
        assertThat(conflictingReplay.body()).contains("CONFLICTING_REPLAY");
        assertThat(jdbc.queryForObject("select count(*) from background_jobs where job_type = ?",
            Integer.class, TelegramWebhookService.JOB_TYPE)).isEqualTo(1);
    }

    @Test
    void unauthorizedUsersAndGroupMessagesAreAcknowledgedWithoutPersistence() throws Exception {
        var otherUser = post(SECRET, update(904, 24680, 24680, "private", "Não autorizado"));
        var groupMessage = post(SECRET, update(905, ALLOWED_USER, -100123, "group", "Mensagem em grupo"));

        assertThat(otherUser.statusCode()).isEqualTo(200);
        assertThat(otherUser.body()).contains("IGNORED_UNAUTHORIZED");
        assertThat(groupMessage.statusCode()).isEqualTo(200);
        assertThat(groupMessage.body()).contains("IGNORED_UNAUTHORIZED");
        assertThat(jdbc.queryForObject("select count(*) from telegram_update_receipts", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from background_jobs where job_type = ?",
            Integer.class, TelegramWebhookService.JOB_TYPE)).isZero();
    }

    @Test
    void invalidWebhookSecretIsRejected() throws Exception {
        var response = post("wrong_secret", update(906, ALLOWED_USER, ALLOWED_USER, "private", "Não registrar"));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(jdbc.queryForObject("select count(*) from telegram_update_receipts", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from background_jobs where job_type = ?",
            Integer.class, TelegramWebhookService.JOB_TYPE)).isZero();
    }

    @Test
    void unsupportedNonTextUpdatesAreAcknowledgedWithoutPersistence() throws Exception {
        var response = post(SECRET, update(907, ALLOWED_USER, ALLOWED_USER, "private", null));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("IGNORED_UNSUPPORTED");
        assertThat(jdbc.queryForObject("select count(*) from telegram_update_receipts", Integer.class)).isZero();
    }

    private HttpResponse<String> post(String secret, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/telegram/webhook"))
            .header("Content-Type", "application/json");
        if (secret != null) builder.header(TelegramWebhookService.SECRET_HEADER, secret);
        return client.send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    private static String update(long updateId, long userId, long chatId, String chatType, String text) {
        String content = text == null ? "\"voice\":{\"file_id\":\"fake-file-id\"}"
            : "\"text\":\"" + text + "\"";
        return """
            {"update_id":%d,"message":{"message_id":42,"from":{"id":%d,"is_bot":false},
             "chat":{"id":%d,"type":"%s"},%s}}
            """.formatted(updateId, userId, chatId, chatType, content);
    }

    private static String approvalCallbackUpdate(long updateId, long userId, long chatId,
                                                 String callbackQueryId, String data) {
        return """
            {"update_id":%d,"callback_query":{"id":"%s","from":{"id":%d,"is_bot":false},
             "message":{"message_id":77,"chat":{"id":%d,"type":"private"}},"data":"%s"}}
            """.formatted(updateId, callbackQueryId, userId, chatId, data);
    }
}
