package br.com.gabinetedigital.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.attachments.transcription")
public record AudioTranscriptionProperties(boolean enabled, String model, int timeoutSeconds) {
    public AudioTranscriptionProperties {
        model = model == null || model.isBlank() ? "gpt-transcribe" : model;
        if (!"gpt-transcribe".equals(model))
            throw new IllegalArgumentException("Use o modelo de transcrição gpt-transcribe.");
        if (timeoutSeconds < 10 || timeoutSeconds > 300)
            throw new IllegalArgumentException("Timeout da transcrição deve ficar entre 10 e 300 segundos.");
    }
}
