package br.com.gabinetedigital.integration.storage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Supabase Storage REST adapter. The service role key is used only by the backend. */
@Component
@ConditionalOnProperty(prefix = "app.attachments.storage", name = "provider", havingValue = "supabase")
public class SupabaseAttachmentStorageGateway implements AttachmentStorageGateway {
    private final AttachmentStorageProperties properties;
    private final HttpClient client;

    @Autowired
    public SupabaseAttachmentStorageGateway(AttachmentStorageProperties properties) {
        this(properties, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    SupabaseAttachmentStorageGateway(AttachmentStorageProperties properties, HttpClient client) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.client = Objects.requireNonNull(client, "client");
        if (!properties.isSupabaseConfigurationValid())
            throw new IllegalStateException("Configuração do armazenamento Supabase incompleta.");
    }

    @Override
    public void store(String objectPath, byte[] content, String contentType) {
        if (content == null || content.length == 0) throw new IllegalArgumentException("Arquivo vazio.");
        if (contentType == null || contentType.isBlank()) throw new IllegalArgumentException("Tipo de arquivo ausente.");
        HttpRequest request = HttpRequest.newBuilder(objectUri(objectPath))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", contentType)
            .header("x-upsert", "true")
            .POST(HttpRequest.BodyPublishers.ofByteArray(content))
            .build();
        send(withApiKey(request), "armazenar arquivo");
    }

    @Override
    public void delete(String objectPath) {
        String safePath = validatePath(objectPath);
        String body = "{\"prefixes\":[\"" + safePath + "\"]}";
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + "/storage/v1/object/" + encode(properties.bucket())))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .method("DELETE", HttpRequest.BodyPublishers.ofString(body))
            .build();
        send(withApiKey(request), "apagar arquivo");
    }

    private HttpRequest withApiKey(HttpRequest request) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
            .timeout(request.timeout().orElse(Duration.ofSeconds(30)))
            .header("apikey", properties.apiKey())
            .method(request.method(), request.bodyPublisher().orElse(HttpRequest.BodyPublishers.noBody()));
        request.headers().map().forEach((name, values) -> values.forEach(value -> builder.header(name, value)));
        if (!properties.apiKey().startsWith("sb_secret_"))
            builder.header("Authorization", "Bearer " + properties.apiKey());
        return builder.build();
    }

    private URI objectUri(String objectPath) {
        return URI.create(baseUrl() + "/storage/v1/object/" + encode(properties.bucket()) + "/" + encodePath(validatePath(objectPath)));
    }

    private String baseUrl() {
        return properties.baseUrl().replaceAll("/+$", "");
    }

    private static String validatePath(String path) {
        if (path == null || !path.matches("telegram/[0-9a-fA-F-]{36}\\.(jpg|png|pdf|docx|ogg|mp3|m4a)"))
            throw new IllegalArgumentException("Caminho de anexo invalido.");
        return path;
    }

    private static String encodePath(String path) {
        return java.util.Arrays.stream(path.split("/", -1)).map(SupabaseAttachmentStorageGateway::encode)
            .collect(java.util.stream.Collectors.joining("/"));
    }

    private static String encode(String segment) {
        return java.net.URLEncoder.encode(segment, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }

    private void send(HttpRequest request, String action) {
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if ("apagar arquivo".equals(action) && response.statusCode() == 404) return;
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new AttachmentStorageException("Supabase recusou a operacao de " + action + ".");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AttachmentStorageException("Operacao Supabase interrompida.", interrupted);
        } catch (IOException failure) {
            throw new AttachmentStorageException("Falha de comunicacao com Supabase.", failure);
        }
    }
}
