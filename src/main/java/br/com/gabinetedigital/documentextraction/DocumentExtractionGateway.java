package br.com.gabinetedigital.documentextraction;

import java.util.UUID;

/** Extracts only the short, structured fields needed to interpret a receipt image. */
public interface DocumentExtractionGateway {
    ReceiptExtractionResult extract(UUID requestId, byte[] image, String mimeType);
}
