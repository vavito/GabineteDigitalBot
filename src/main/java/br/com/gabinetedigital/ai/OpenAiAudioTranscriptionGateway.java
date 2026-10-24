package br.com.gabinetedigital.ai;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** OpenAI file transcription adapter. Transcript text is returned to the caller and never logged here. */
@Component
@ConditionalOnProperty(prefix = "app.attachments.transcription", name = "enabled", havingValue = "true")
public class OpenAiAudioTranscriptionGateway implements AudioTranscriptionGateway {
    private static final URI ENDPOINT = URI.create("https://api.openai.com/v1/audio/transcriptions");
    private static final String PROMPT = "Áudio em português do Brasil. Preserve com fidelidade nomes próprios, "
        + "datas, horários, valores e moeda; não complete trechos que não forem audíveis.";

    private final AiProperties aiProperties;
    private final AudioTranscriptionProperties transcriptionProperties;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final OggAudioConverter converter;

    public OpenAiAudioTranscriptionGateway(AiProperties aiProperties,
                                          AudioTranscriptionProperties transcriptionProperties,
                                          ObjectMapper mapper) {
        this.aiProperties = Objects.requireNonNull(aiProperties);
        this.transcriptionProperties = Objects.requireNonNull(transcriptionProperties);
        this.mapper = Objects.requireNonNull(mapper);
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        this.converter = new OggAudioConverter();
    }

    @Override
    public String transcribe(byte[] audio, String extension, String mimeType) {
        if (aiProperties.apiKey() == null || aiProperties.apiKey().isBlank())
            throw new AudioTranscriptionException("OPENAI_API_KEY não está configurada.");
        if (audio == null || audio.length == 0 || audio.length > 20L * 1024 * 1024)
            throw new AudioTranscriptionException("Áudio vazio ou acima do limite permitido.");

        String normalizedExtension = extension == null ? "" : extension.toLowerCase(java.util.Locale.ROOT);
        byte[] upload = audio;
        if ("ogg".equals(normalizedExtension)) {
            upload = converter.toMp3(audio);
            normalizedExtension = "mp3";
        }
        String contentType = switch (normalizedExtension) {
            case "mp3" -> "audio/mpeg";
            case "m4a" -> "audio/mp4";
            default -> throw new AudioTranscriptionException("Formato de áudio não aceito para transcrição.");
        };

        String boundary = "----GabineteAudio" + java.util.UUID.randomUUID().toString().replace("-", "");
        byte[] body = multipart(boundary, upload, normalizedExtension, contentType);
        HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
            .timeout(Duration.ofSeconds(transcriptionProperties.timeoutSeconds()))
            .header("Authorization", "Bearer " + aiProperties.apiKey())
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AudioTranscriptionException("A transcrição foi interrompida.");
        } catch (IOException failure) {
            throw new AudioTranscriptionException("Falha de comunicação ao transcrever o áudio.");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new AudioTranscriptionException("A OpenAI recusou a transcrição (HTTP " + response.statusCode() + ").");
        try {
            var result = mapper.readTree(response.body());
            String text = result.path("text").asString("").strip();
            if (text.isBlank()) throw new AudioTranscriptionException("Não foi possível reconhecer fala no áudio.");
            if (result.path("languages").isArray() && result.path("languages").isEmpty())
                throw new AudioTranscriptionException("O idioma do áudio não foi identificado com segurança.");
            return text;
        } catch (AudioTranscriptionException failure) {
            throw failure;
        } catch (RuntimeException invalidResponse) {
            throw new AudioTranscriptionException("A resposta da transcrição veio em formato inválido.");
        }
    }

    private byte[] multipart(String boundary, byte[] audio, String extension, String contentType) {
        try {
            var body = new ByteArrayOutputStream(audio.length + 1024);
            part(body, boundary, "model", transcriptionProperties.model());
            part(body, boundary, "response_format", "json");
            part(body, boundary, "prompt", PROMPT);
            write(body, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio."
                + extension + "\"\r\nContent-Type: " + contentType + "\r\n\r\n");
            body.write(audio);
            write(body, "\r\n--" + boundary + "--\r\n");
            return body.toByteArray();
        } catch (IOException impossible) {
            throw new AudioTranscriptionException("Não foi possível preparar o áudio para transcrição.");
        }
    }

    private static void part(ByteArrayOutputStream body, String boundary, String name, String value) throws IOException {
        write(body, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n");
    }

    private static void write(ByteArrayOutputStream body, String value) throws IOException {
        body.write(value.getBytes(StandardCharsets.UTF_8));
    }
}
