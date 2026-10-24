package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.ai.AudioTranscriptionGateway;
import br.com.gabinetedigital.ai.AudioTranscriptionException;
import br.com.gabinetedigital.ai.LlmGateway;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Transcribes authorized Telegram audio in memory and hands it to the normal assistant pipeline. */
@Service
@ConditionalOnProperty(prefix = "app.attachments.transcription", name = "enabled", havingValue = "true")
public class TelegramAudioProcessor {
    private final AudioTranscriptionGateway transcriptions;
    private final LlmGateway audioLlmGateway;
    private final TelegramMessageWorker messages;

    public TelegramAudioProcessor(AudioTranscriptionGateway transcriptions,
                                  @Qualifier("audioLlmGateway") LlmGateway audioLlmGateway,
                                  TelegramMessageWorker messages) {
        this.transcriptions = transcriptions;
        this.audioLlmGateway = audioLlmGateway;
        this.messages = messages;
    }

    public void process(TelegramAttachmentRecord attachment, byte[] content, ValidatedAttachment detected) {
        String transcript;
        try {
            transcript = transcriptions.transcribe(content, detected.extension(), detected.mimeType());
            if (transcript == null || transcript.isBlank()) throw new AudioTranscriptionException("Transcrição vazia.");
        } catch (RuntimeException failure) {
            // Never include provider errors, file contents or transcripts in delivery text or logs.
            messages.enqueueAudioTranscriptionFailure(attachment);
            return;
        }
        try {
            messages.processAudioTranscript(attachment, transcript, audioLlmGateway);
        } catch (RuntimeException failure) {
            messages.enqueueAudioResponseFailure(attachment);
        }
    }
}
