package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.delivery.DeliveryFailure;
import br.com.gabinetedigital.delivery.DeliveryGateway;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Telegram Bot API sender. It is instantiated only when outbound delivery is explicitly enabled. */
@Component
@Primary
@ConditionalOnProperty(prefix = "app.telegram", name = {"enabled", "send-enabled"}, havingValue = "true")
public class TelegramDeliveryGateway implements DeliveryGateway, TelegramCallbackAnswerGateway {
    private static final int TELEGRAM_TEXT_LIMIT = 3_900;
    private final String endpoint;
    private final HttpClient client;
    private final ObjectMapper objectMapper;
    private final String allowedRecipient;

    @Autowired
    public TelegramDeliveryGateway(TelegramProperties properties, ObjectMapper objectMapper) {
        this(properties.botToken(), Long.toString(properties.requiredAllowedUserId()), objectMapper, HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build());
    }

    TelegramDeliveryGateway(String botToken, String allowedRecipient, ObjectMapper objectMapper, HttpClient client) {
        if (botToken == null || botToken.isBlank())
            throw new IllegalStateException("Configure TELEGRAM_BOT_TOKEN antes de ativar o envio Telegram.");
        this.endpoint = "https://api.telegram.org/bot" + botToken + "/sendMessage";
        this.objectMapper = objectMapper;
        this.client = client;
        if (allowedRecipient == null || !allowedRecipient.matches("[1-9][0-9]*"))
            throw new IllegalStateException("Usuario Telegram autorizado invalido.");
        this.allowedRecipient = allowedRecipient;
    }

    @Override
    public SendReceipt send(DeliveryMessage message) {
        if (!allowedRecipient.equals(message.recipient()))
            throw new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT,
                "Destinatario da entrega difere do usuario Telegram autorizado.");
        if (!"TELEGRAM".equalsIgnoreCase(message.channel()))
            throw new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT,
                "O transporte Telegram aceita somente entregas do canal TELEGRAM.");
        List<String> chunks = split(TelegramTextFormatter.plainText(message.content()));
        List<Long> messageIds = new ArrayList<>(chunks.size());
        for (int index = 0; index < chunks.size(); index++) {
            String markup = index == chunks.size() - 1 ? message.replyMarkupJson() : null;
            HttpResponse<String> response = post(message.recipient(), chunks.get(index), markup);
            JsonNode body = parse(response.body());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw classifyFailure(response.statusCode(), messageIds.isEmpty());
            }
            if (body == null || !body.path("ok").asBoolean(false)) {
                int code = body == null ? 0 : body.path("error_code").asInt(0);
                throw classifyFailure(code, messageIds.isEmpty());
            }
            long sentId = body.path("result").path("message_id").asLong(0);
            if (sentId <= 0) {
                throw new DeliveryFailure(DeliveryFailure.Certainty.UNCERTAIN,
                    "Telegram nao confirmou o identificador da mensagem enviada.");
            }
            messageIds.add(sentId);
        }
        if (messageIds.size() == 1) return new SendReceipt(Long.toString(messageIds.getFirst()));
        return new SendReceipt(messageIds.getFirst() + "-" + messageIds.getLast() + "-parts-" + messageIds.size());
    }

    @Override
    public void answerCallback(String callbackQueryId, String text) {
        if (callbackQueryId == null || callbackQueryId.isBlank() || callbackQueryId.length() > 200) return;
        try {
            var payload = objectMapper.createObjectNode();
            payload.put("callback_query_id", callbackQueryId);
            if (text != null && !text.isBlank()) payload.put("text", text);
            var response = post("answerCallbackQuery", payload);
            var body = parse(response.body());
            if (response.statusCode() < 200 || response.statusCode() >= 300 || body == null
                || !body.path("ok").asBoolean(false))
                throw classifyFailure(response.statusCode(), true);
        } catch (RuntimeException failure) {
            throw failure;
        }
    }

    private HttpResponse<String> post(String chatId, String text, String replyMarkupJson) {
        try {
            var payload = objectMapper.createObjectNode();
            payload.put("chat_id", chatId);
            payload.put("text", text);
            if (replyMarkupJson != null) {
                JsonNode markup = objectMapper.readTree(replyMarkupJson);
                if (markup == null || !markup.isObject())
                    throw new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT,
                        "Teclado Telegram invalido.");
                payload.set("reply_markup", markup);
            }
            return post("sendMessage", payload);
        } catch (DeliveryFailure failure) {
            throw failure;
        } catch (RuntimeException invalidMarkup) {
            throw new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT,
                "Teclado Telegram invalido.", invalidMarkup);
        }
    }

    private HttpResponse<String> post(String method, tools.jackson.databind.JsonNode payload) {
        try {
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint.replace("sendMessage", method)))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new DeliveryFailure(DeliveryFailure.Certainty.UNCERTAIN,
                "Envio Telegram interrompido; o resultado e incerto.", interrupted);
        } catch (IOException | IllegalArgumentException failure) {
            throw new DeliveryFailure(DeliveryFailure.Certainty.UNCERTAIN,
                "Falha de comunicacao com Telegram; o resultado e incerto.", failure);
        }
    }

    private JsonNode parse(String responseBody) {
        try {
            return objectMapper.readTree(responseBody);
        } catch (RuntimeException invalidJson) {
            return null;
        }
    }

    private static DeliveryFailure classifyFailure(int status, boolean firstPart) {
        if (status == 429 && firstPart)
            return new DeliveryFailure(DeliveryFailure.Certainty.RETRYABLE,
                "Telegram limitou a frequencia; a entrega pode ser tentada novamente.");
        if (status >= 400 && status < 500 && status != 408 && firstPart)
            return new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT,
                "Telegram recusou a entrega com erro de solicitacao.");
        if (status >= 500 || status == 408 || status == 429 || !firstPart || status == 0)
            return new DeliveryFailure(DeliveryFailure.Certainty.UNCERTAIN,
                "Telegram nao confirmou a entrega; ela nao sera reenviada automaticamente.");
        return new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT,
            "Telegram recusou a entrega.");
    }

    private static List<String> split(String content) {
        if (content == null || content.isBlank())
            throw new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT, "Conteudo Telegram vazio.");
        List<String> chunks = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();
        int count = 0;
        for (int offset = 0; offset < content.length();) {
            int codePoint = content.codePointAt(offset);
            int width = Character.charCount(codePoint);
            if (count == TELEGRAM_TEXT_LIMIT) {
                chunks.add(chunk.toString());
                chunk.setLength(0);
                count = 0;
            }
            chunk.appendCodePoint(codePoint);
            count++;
            offset += width;
        }
        if (!chunk.isEmpty()) chunks.add(chunk.toString());
        return List.copyOf(chunks);
    }
}
