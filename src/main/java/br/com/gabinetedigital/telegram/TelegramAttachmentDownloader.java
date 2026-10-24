package br.com.gabinetedigital.telegram;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Downloads only file IDs already persisted for the authenticated private Telegram user. */
@Component
@ConditionalOnProperty(prefix = "app.attachments", name = "enabled", havingValue = "true")
public class TelegramAttachmentDownloader {
    private final String botToken;
    private final HttpClient client;
    private final ObjectMapper mapper;

    @Autowired
    public TelegramAttachmentDownloader(TelegramProperties properties, ObjectMapper mapper) {
        this(properties.botToken(), mapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    TelegramAttachmentDownloader(String botToken, ObjectMapper mapper, HttpClient client) {
        this.botToken = botToken == null ? "" : botToken;
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.client = Objects.requireNonNull(client, "client");
    }

    public TelegramDownloadedFile download(String fileId, long maxBytes) {
        if (botToken.isBlank()) throw new TelegramAttachmentException("Token Telegram não configurado.", true);
        if (fileId == null || fileId.isBlank() || fileId.length() > 512)
            throw new TelegramAttachmentException("Referência de arquivo inválida.", true);
        JsonNode file = getFile(fileId);
        long declaredSize = file.path("file_size").asLong(-1);
        if (declaredSize > maxBytes) throw new TelegramAttachmentException("Arquivo acima do limite de tamanho.", true);
        String filePath = file.path("file_path").asString("");
        if (!safeTelegramPath(filePath)) throw new TelegramAttachmentException("Caminho Telegram inválido.", true);
        URI downloadUri = URI.create("https://api.telegram.org/file/bot" + botToken + "/" + encodePath(filePath));
        HttpResponse<byte[]> response = send(HttpRequest.newBuilder(downloadUri).timeout(Duration.ofSeconds(60)).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new TelegramAttachmentException("Telegram não entregou o arquivo.", response.statusCode() < 500);
        byte[] bytes = response.body();
        if (bytes == null || bytes.length == 0) throw new TelegramAttachmentException("Telegram entregou arquivo vazio.", true);
        if (bytes.length > maxBytes) throw new TelegramAttachmentException("Arquivo acima do limite de tamanho.", true);
        if (declaredSize >= 0 && declaredSize != bytes.length)
            throw new TelegramAttachmentException("Tamanho do arquivo não confere com o recebido.", true);
        return new TelegramDownloadedFile(bytes);
    }

    private JsonNode getFile(String fileId) {
        URI uri = URI.create("https://api.telegram.org/bot" + botToken + "/getFile?file_id="
            + URLEncoder.encode(fileId, StandardCharsets.UTF_8));
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        JsonNode body;
        try {
            body = mapper.readTree(response.body());
        } catch (RuntimeException invalidResponse) {
            throw new TelegramAttachmentException("Resposta inválida do Telegram ao localizar arquivo.", false, invalidResponse);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300 || body == null
            || !body.path("ok").asBoolean(false)) {
            int status = response.statusCode();
            throw new TelegramAttachmentException("Telegram recusou o download do arquivo.", status >= 400 && status < 500);
        }
        JsonNode result = body.get("result");
        if (result == null || !result.path("file_path").isTextual())
            throw new TelegramAttachmentException("Telegram não informou o caminho do arquivo.", false);
        return result;
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return client.send(request, handler);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new TelegramAttachmentException("Download Telegram interrompido.", false, interrupted);
        } catch (IOException | IllegalArgumentException failure) {
            throw new TelegramAttachmentException("Falha de comunicação com Telegram.", false, failure);
        }
    }

    private static boolean safeTelegramPath(String path) {
        return path != null && path.length() <= 512 && path.matches("[A-Za-z0-9_./-]+")
            && !path.startsWith("/") && java.util.Arrays.stream(path.split("/", -1)).noneMatch(".."::equals);
    }

    private static String encodePath(String path) {
        return java.util.Arrays.stream(path.split("/", -1))
            .map(part -> URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20"))
            .collect(java.util.stream.Collectors.joining("/"));
    }
}
