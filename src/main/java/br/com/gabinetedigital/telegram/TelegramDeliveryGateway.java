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
        this.endpoint = "https://api.telegram.org/bot" + botToken + "/";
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
        String content = TelegramTextFormatter.plainText(message.content());
        boolean terminal = content != null && content.lines().anyMatch(line -> line.startsWith("📋 Projuris · Painel pessoal · "));
        boolean summary = content != null && content.lines().anyMatch(line -> line.startsWith("Resumo diário · "));
        List<String> chunks = split(content);
        List<Long> messageIds = new ArrayList<>(chunks.size());
        for (int index = 0; index < chunks.size(); index++) {
            String markup = index == chunks.size() - 1 ? message.replyMarkupJson() : null;
            if (index == chunks.size() - 1 && markup == null)
                markup = contextualMarkup(content, terminal);
            HttpResponse<String> response = sendRichMessage(message.recipient(), chunks.get(index), markup, terminal, summary);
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

    private HttpResponse<String> sendRichMessage(String chatId, String text, String replyMarkupJson,
                                                 boolean terminal, boolean summary) {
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
            payload.remove("text");
            String html = richHtml(text, terminal, summary);
            payload.putObject("rich_message").put("html", html);
            var response = post("sendRichMessage", payload);
            // These responses definitively reject the request, so a compatibility send cannot duplicate it.
            if (response.statusCode() == 404 || response.statusCode() == 400) {
                payload.remove("rich_message");
                payload.put("text", html
                    .replace("<hr/>", "\n").replace("<h4>", "<b>").replace("</h4>", "</b>\n")
                    .replace("<p>", "").replace("</p>", "\n\n").replace("<br/>", "\n").strip());
                payload.put("parse_mode", "HTML");
                return post("sendMessage", payload);
            }
            return response;
        } catch (DeliveryFailure failure) {
            throw failure;
        } catch (RuntimeException invalidMarkup) {
            throw new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT,
                "Teclado Telegram invalido.", invalidMarkup);
        }
    }

    private String contextualMarkup(String content, boolean terminal) {
        var keyboard = objectMapper.createObjectNode();
        var buttons = keyboard.putArray("inline_keyboard").addArray();
        if (terminal) content.lines().filter(line -> line.matches(
            "/projuris (todas|hoje|atrasadas|futuras)( resumo)?( prazo [0-9-]{10})? página [0-9]+ [0-9]+ por página"))
            .reduce((first, last) -> last).ifPresent(command -> {
                var button = buttons.addObject();
                button.put("text", "Copiar próxima página");
                button.putObject("copy_text").put("text", command);
            });
        if (terminal) {
            var tasks = java.util.regex.Pattern.compile("(?m)^[0-9]+\\. [^\\n]+ · #([0-9]{1,18})$").matcher(content);
            while (tasks.find()) {
                keyboard.withArray("inline_keyboard").addArray().addObject()
                    .put("text", "Ver descrição #" + tasks.group(1))
                    .put("callback_data", "projuris:desc:" + tasks.group(1));
            }
            buttons.addObject().put("text", "Abrir Projuris")
                .put("url", "https://app.projurisadv.com.br/home/tarefa");
        } else {
            var sheet = java.util.regex.Pattern.compile(
                "https://docs\\.google\\.com/spreadsheets/d/[A-Za-z0-9_-]+").matcher(content);
            if (sheet.find()) buttons.addObject().put("text", "Abrir planilha").put("url", sheet.group());
        }
        return buttons.isEmpty() ? null : keyboard.toString();
    }

    private static String richHtml(String text, boolean terminal, boolean summary) {
        var html = new StringBuilder();
        for (String section : text.split("\\n\\s*\\n")) {
            if (section.isBlank()) continue;
            String[] lines = section.split("\\n");
            if (summary && (lines[0].startsWith("🗓 Google Agenda · ")
                || lines[0].startsWith("☑️ Google Agenda · ") || lines[0].startsWith("⚖️ Projuris"))) {
                html.append("<hr/>");
            }
            if ((terminal || summary) && lines.length > 1 && lines[0].matches("[0-9]+\\. .*")) {
                if (summary) {
                    html.append("<br/><p><b>").append(escapeHtml(lines[0])).append("</b><br/>");
                } else {
                    html.append("<hr/><h4>").append(escapeHtml(lines[0])).append("</h4><p>");
                }
                for (int i = 1; i < lines.length; i++) {
                    if (i > 1) html.append("<br/>");
                    int colon = lines[i].indexOf(": ");
                    if (colon > 0 && colon < 20) {
                        html.append("<code>").append(escapeHtml(lines[i].substring(0, colon + 1)))
                            .append("</code>").append(escapeHtml(lines[i].substring(colon + 1)));
                    } else html.append(escapeHtml(lines[i]));
                }
                html.append("</p>");
            } else {
                html.append("<p>");
                for (int i = 0; i < lines.length; i++) {
                    if (i > 0) html.append("<br/>");
                    String line = escapeHtml(lines[i]);
                    if (lines[i].startsWith("/projuris ")) html.append("<code>").append(line).append("</code>");
                    else if (terminal && lines[i].startsWith("Descrição: "))
                        html.append("<code>Descrição:</code><br/>").append(escapeHtml(lines[i].substring(11)));
                    else if (lines[i].matches("(?iu)^.{0,5}(?:valor|categoria|data|status|cliente|responsáveis|descrição|negócio|pagador|processo|data prevista|data fatal|horário|início|fim|local|planilha|aba|intervalo|total|situação|vencimento|período): .+")) {
                        int colon = lines[i].indexOf(": ");
                        html.append("<code>").append(escapeHtml(lines[i].substring(0, colon + 1)))
                            .append("</code>").append(escapeHtml(lines[i].substring(colon + 1)));
                    }
                    else if (i == 0 && (terminal || summary || lines.length > 1))
                        html.append("<b>").append(line).append("</b>");
                    else html.append(line);
                }
                html.append("</p>");
            }
        }
        return html.toString();
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private HttpResponse<String> post(String method, tools.jackson.databind.JsonNode payload) {
        try {
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint + method))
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
                int boundary = chunk.lastIndexOf("\n\n");
                if (boundary < chunk.length() / 2) boundary = chunk.lastIndexOf("\n");
                if (boundary < chunk.length() / 2) boundary = chunk.length();
                chunks.add(chunk.substring(0, boundary));
                chunk.delete(0, boundary);
                while (!chunk.isEmpty() && chunk.charAt(0) == '\n') chunk.deleteCharAt(0);
                count = chunk.codePointCount(0, chunk.length());
            }
            chunk.appendCodePoint(codePoint);
            count++;
            offset += width;
        }
        if (!chunk.isEmpty()) chunks.add(chunk.toString());
        return List.copyOf(chunks);
    }
}
