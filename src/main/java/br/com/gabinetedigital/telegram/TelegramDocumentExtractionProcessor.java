package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.ai.LlmGateway;
import br.com.gabinetedigital.documentextraction.DocumentExtractionGateway;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Analyzes images in memory and hands only concise, context-relevant findings to the assistant. */
@Service
@ConditionalOnProperty(prefix = "app.attachments.document-extraction", name = "enabled", havingValue = "true")
public class TelegramDocumentExtractionProcessor {
    private final DocumentExtractionGateway extraction;
    private final LlmGateway assistantGateway;
    private final TelegramAttachmentRepository attachments;
    private final TelegramMessageWorker messages;

    public TelegramDocumentExtractionProcessor(DocumentExtractionGateway extraction,
                                               @Qualifier("documentExtractionLlmGateway") LlmGateway assistantGateway,
                                               TelegramAttachmentRepository attachments,
                                               TelegramMessageWorker messages) {
        this.extraction = extraction;
        this.assistantGateway = assistantGateway;
        this.attachments = attachments;
        this.messages = messages;
    }

    public void process(TelegramAttachmentRecord attachment, byte[] image, ValidatedAttachment detected) {
        try {
            String userContext = attachments.caption(attachment.id()).orElse("");
            var result = extraction.analyze(attachment.id(), image, detected.mimeType(), userContext);
            messages.processImageAnalysis(attachment, userContext, result, assistantGateway);
        } catch (RuntimeException failure) {
            // Never include provider errors, image data or extracted fields in a user-facing failure or log.
            messages.enqueueImageAnalysisFailure(attachment);
        }
    }
}
