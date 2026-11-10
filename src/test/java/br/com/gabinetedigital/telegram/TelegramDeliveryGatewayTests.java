package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.delivery.DeliveryFailure;
import br.com.gabinetedigital.delivery.DeliveryGateway;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TelegramDeliveryGatewayTests {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void refusesQueuedDeliveryToAnOldOrDifferentAuthorizedUserBeforeNetworkAccess() {
        HttpClient client = mock(HttpClient.class);
        var gateway = new TelegramDeliveryGateway("fake", "999999999", objectMapper, client);
        assertThatThrownBy(() -> gateway.send(message("Dados privados")))
            .isInstanceOf(DeliveryFailure.class)
            .extracting(failure -> ((DeliveryFailure) failure).certainty())
            .isEqualTo(DeliveryFailure.Certainty.PERMANENT);
        org.mockito.Mockito.verifyNoInteractions(client);
    }

    @Test
    void sendsJsonToTelegramAndReturnsTheProviderMessageId() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = response(200, """
            {"ok":true,"result":{"message_id":765}}
            """);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        var gateway = new TelegramDeliveryGateway("12345:fake_token", "123456789", objectMapper, client);

        var receipt = gateway.send(message("Ola 👋"));

        assertThat(receipt.providerMessageId()).isEqualTo("765");
        var captor = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(captor.getValue().uri().toString())
            .isEqualTo("https://api.telegram.org/bot12345:fake_token/sendRichMessage");
        assertThat(captor.getValue().headers().firstValue("Content-Type").orElseThrow())
            .contains("application/json");
    }

    @Test
    void onlyAConfirmedRateLimitBeforeAnyPartIsRetriedAutomatically() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> limited = response(200, "{\"ok\":false,\"error_code\":429}");
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(limited);
        var gateway = new TelegramDeliveryGateway("fake", "123456789", objectMapper, client);

        assertThatThrownBy(() -> gateway.send(message("Resposta")))
            .isInstanceOf(DeliveryFailure.class)
            .extracting(failure -> ((DeliveryFailure) failure).certainty())
            .isEqualTo(DeliveryFailure.Certainty.RETRYABLE);
    }

    @Test
    void splitsLongContentWithinTelegramLimitAndTreatsLaterPartFailureAsUncertain() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> firstPart = response(200, "{\"ok\":true,\"result\":{\"message_id\":10}}");
        HttpResponse<String> limited = response(429, "{\"ok\":false,\"error_code\":429}");
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(firstPart)
            .thenReturn(limited);
        var gateway = new TelegramDeliveryGateway("fake", "123456789", objectMapper, client);

        assertThatThrownBy(() -> gateway.send(message("a".repeat(4_000))))
            .isInstanceOf(DeliveryFailure.class)
            .extracting(failure -> ((DeliveryFailure) failure).certainty())
            .isEqualTo(DeliveryFailure.Certainty.UNCERTAIN);
        verify(client, org.mockito.Mockito.times(2))
            .send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    private static DeliveryGateway.DeliveryMessage message(String content) {
        return new DeliveryGateway.DeliveryMessage(java.util.UUID.randomUUID(), "telegram:test",
            "TELEGRAM", "123456789", content);
    }

    private static HttpResponse<String> response(int status, String body) {
        @SuppressWarnings("unchecked")
        HttpResponse<String> response = (HttpResponse<String>) mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return response;
    }
}
