package br.com.gabinetedigital;

import java.net.URI;
import java.net.http.*;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CoreApiTests {
    @LocalServerPort int port;
    final HttpClient client = HttpClient.newHttpClient();

    HttpResponse<String> request(String method, String path, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
    UUID business() throws Exception {
        var id = UUID.randomUUID();
        assertThat(request("POST", "/api/businesses", """
            {"requestId":"%s","name":"Obra teste %s","financialContext":"BUSINESS"}
            """.formatted(id, id)).statusCode()).isEqualTo(200);
        return id;
    }
    String expense(UUID id, UUID business, String amount) {
        return """
            {"requestId":"%s","businessId":"%s","amount":%s,"currency":"BRL",
             "occurredOn":"2026-10-23","category":"Material","description":"Cimento","payer":"Titular"}
            """.formatted(id, business, amount);
    }
    @Test void recordsExpenseOnceAndSeparatesBusinesses() throws Exception {
        var business = business(); var other = business(); var id = UUID.randomUUID();
        var body = expense(id, business, "850.00");
        assertThat(request("POST", "/api/expenses", body).statusCode()).isEqualTo(200);
        assertThat(request("POST", "/api/expenses", body).statusCode()).isEqualTo(200);
        var list = request("GET", "/api/expenses?businessId=" + business, null);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).containsOnlyOnce(id.toString()).contains("850.00");
        assertThat(request("GET", "/api/expenses?businessId=" + other, null).body()).isEqualTo("[]");
        assertThat(request("POST", "/api/expenses", expense(id, business, "900.00")).statusCode()).isEqualTo(409);
        assertThat(request("GET", "/api/expenses?businessId=" + business, null).body()).contains("850.00");
    }
    @Test void rejectsInvalidMoneyAndMissingBusiness() throws Exception {
        var business = business();
        for (var amount : new String[]{"-1.00", "0", "1.001"}) {
            assertThat(request("POST", "/api/expenses", expense(UUID.randomUUID(), business, amount)).statusCode())
                .isEqualTo(400);
        }
        assertThat(request("POST", "/api/expenses", expense(UUID.randomUUID(), UUID.randomUUID(), "10.00"))
            .statusCode()).isEqualTo(404);
        assertThat(request("GET", "/api/expenses?businessId=invalid", null).statusCode()).isEqualTo(400);
    }
    @Test void completesTaskAndReplayDoesNotReopenIt() throws Exception {
        var id = UUID.randomUUID();
        var body = """
            {"requestId":"%s","description":"Conferir recibo","priority":"HIGH",
             "dueAt":"2026-10-24T10:00:00Z"}
            """.formatted(id);
        assertThat(request("POST", "/api/tasks", body).statusCode()).isEqualTo(200);
        var done = request("PATCH", "/api/tasks/" + id + "/complete", null);
        assertThat(done.statusCode()).isEqualTo(200);
        assertThat(done.body()).contains("COMPLETED");
        assertThat(request("POST", "/api/tasks", body).body()).contains("COMPLETED");
        assertThat(request("GET", "/api/tasks?status=PENDING", null).body()).doesNotContain(id.toString());
        assertThat(request("GET", "/api/tasks?status=COMPLETED", null).body()).contains(id.toString());
        assertThat(request("PATCH", "/api/tasks/" + UUID.randomUUID() + "/complete", null).statusCode()).isEqualTo(404);
    }
    @Test void assistantEndpointUsesSimulatedProviderAndValidatesRequests() throws Exception {
        var id=UUID.randomUUID();
        var body="""
            {"requestId":"%s","text":"negocios"}
            """.formatted(id);
        var first=request("POST","/api/assistant/messages",body);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.body()).contains("simulated").contains("COMPLETED");
        assertThat(first.body()).contains("conversationId");
        assertThat(request("POST","/api/assistant/messages",body).body()).isEqualTo(first.body());
        assertThat(request("POST","/api/assistant/messages","""
            {"requestId":"%s","text":"tarefas"}
            """.formatted(id)).statusCode()).isEqualTo(409);
        assertThat(request("POST","/api/assistant/messages","{\"text\":\" \"}").statusCode()).isEqualTo(400);
        assertThat(request("POST","/api/assistant/messages","""
            {"requestId":"%s","conversationId":"%s","text":"continuar"}
            """.formatted(UUID.randomUUID(),UUID.randomUUID())).statusCode()).isEqualTo(404);
    }
    @Test void validatesTaskInputAndHealth() throws Exception {
        assertThat(request("POST", "/api/tasks", """
            {"requestId":"%s","description":" ","priority":"HIGH"}
            """.formatted(UUID.randomUUID())).statusCode()).isEqualTo(400);
        assertThat(request("GET", "/api/tasks?page=-1", null).statusCode()).isEqualTo(400);
        assertThat(request("GET", "/actuator/health", null).statusCode()).isEqualTo(200);
    }
    @Test void createsListsAndCancelsReminderWithItsNamedTimeZone() throws Exception {
        var id = UUID.randomUUID();
        var dueAt = LocalDateTime.now(ZoneId.of("America/Sao_Paulo")).plusDays(2).withSecond(0).withNano(0);
        var body = """
            {"requestId":"%s","description":"Conferir agenda","dueAt":"%s"}
            """.formatted(id, dueAt);
        var created = request("POST", "/api/reminders", body);
        assertThat(created.statusCode()).isEqualTo(200);
        assertThat(created.body()).contains("SCHEDULED", dueAt.toString(), "America/Sao_Paulo");
        assertThat(request("POST", "/api/reminders", body).body()).isEqualTo(created.body());
        assertThat(request("GET", "/api/reminders?status=SCHEDULED", null).body()).contains(id.toString());
        assertThat(request("PATCH", "/api/reminders/" + id + "/cancel", null).body()).contains("CANCELLED");
        assertThat(request("GET", "/api/reminders?status=SCHEDULED", null).body()).doesNotContain(id.toString());
        assertThat(request("GET", "/api/reminders?status=CANCELLED", null).body()).contains(id.toString());
        assertThat(request("POST", "/api/reminders", """
            {"requestId":"%s","description":"Horario invalido","dueAt":"2026-03-08T02:30:00",
             "timeZone":"America/New_York"}
            """.formatted(UUID.randomUUID())).statusCode()).isEqualTo(400);
    }
    @Test void businessAliasesCanBeAddedAndResolvedThroughHttp() throws Exception {
        var business=business();var alias="São José "+UUID.randomUUID();
        var body="{\"alias\":\""+alias+"\"}";
        var response=request("POST","/api/businesses/"+business+"/aliases",body);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("aliases").doesNotContain("normalizedName").doesNotContain("version");
        var encoded=java.net.URLEncoder.encode(alias,java.nio.charset.StandardCharsets.UTF_8);
        var resolved=request("GET","/api/businesses/resolve?reference="+encoded,null);
        assertThat(resolved.statusCode()).isEqualTo(200);
        assertThat(resolved.body()).contains("RESOLVED").contains(business.toString());
        assertThat(request("POST","/api/businesses/"+business+"/aliases","{\"alias\":\" \"}").statusCode()).isEqualTo(400);
    }
}
