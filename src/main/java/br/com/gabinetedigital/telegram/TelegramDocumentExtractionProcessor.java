package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.ai.LlmGateway;
import br.com.gabinetedigital.documentextraction.DocumentExtractionGateway;
import br.com.gabinetedigital.documentextraction.ReceiptExtractionResult;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Extracts receipt images in memory and hands only short structured fields to the assistant. */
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
            ReceiptExtractionResult result = extraction.extract(attachment.id(), image, detected.mimeType());
            switch (result.documentKind()) {
                case RECEIPT -> messages.processReceiptExtraction(attachment,
                    attachments.caption(attachment.id()).orElse(""), result, assistantGateway);
                case OTHER -> messages.enqueueNotReceiptNotice(attachment);
                case UNCLEAR -> messages.enqueueUnclearReceiptNotice(attachment);
            }
        } catch (RuntimeException failure) {
            // Never include provider errors, image data or extracted fields in a user-facing failure or log.
            messages.enqueueDocumentExtractionFailure(attachment);
        }
    }
}
