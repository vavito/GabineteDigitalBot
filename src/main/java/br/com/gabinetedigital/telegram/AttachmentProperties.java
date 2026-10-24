package br.com.gabinetedigital.telegram;

import jakarta.validation.constraints.AssertTrue;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.attachments")
public record AttachmentProperties(boolean enabled, long maxFileSizeBytes, int maxAudioDurationSeconds,
                                   int maxDocumentPages) {
    @AssertTrue(message = "Limites de anexos inválidos: tamanho <= 20 MB, áudio <= 10 minutos e documento <= 50 páginas.")
    public boolean hasSupportedLimits() {
        return maxFileSizeBytes > 0 && maxFileSizeBytes <= 20L * 1024 * 1024
            && maxAudioDurationSeconds > 0 && maxAudioDurationSeconds <= 600
            && maxDocumentPages > 0 && maxDocumentPages <= 50;
    }
}
