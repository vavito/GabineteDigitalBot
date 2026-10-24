package br.com.gabinetedigital.telegram;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.security.public-webhook-only=true",
    "app.telegram.enabled=true",
    "app.telegram.bot-token=test_bot_token",
    "app.telegram.allowed-user-id=123456789",
    "app.telegram.webhook-secret=unit_test_secret"
})
@ActiveProfiles("test")
class PublicWebhookOnlyFilterTests {
    @LocalServerPort int port;
    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void onlyPostWebhookPathCanReachTheApplication() throws Exception {
        var protectedApi = send("POST", "/api/assistant/messages");
        var wrongMethod = send("GET", "/api/telegram/webhook");
        var wrongPath = send("POST", "/api/telegram/webhook/extra");
        var webhookWithoutSecret = send("POST", "/api/telegram/webhook");

        assertThat(protectedApi.statusCode()).isEqualTo(404);
        assertThat(wrongMethod.statusCode()).isEqualTo(404);
        assertThat(wrongPath.statusCode()).isEqualTo(404);
        assertThat(webhookWithoutSecret.statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> send(String method, String path) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if ("POST".equals(method)) builder.header("Content-Type", "application/json").POST(
            HttpRequest.BodyPublishers.ofString("{}"));
        else builder.GET();
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
