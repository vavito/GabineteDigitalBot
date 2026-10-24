package br.com.gabinetedigital.documentextraction;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Short-lived structured fields extracted from a receipt image; never contains full OCR text. */
public record ReceiptExtractionResult(
    DocumentKind documentKind,
    String merchant,
    BigDecimal amount,
    String currency,
    LocalDate occurredOn,
    String description,
    List<String> uncertainFields
) {
    public ReceiptExtractionResult {
        uncertainFields = uncertainFields == null ? List.of() : List.copyOf(uncertainFields);
    }

    public enum DocumentKind {
        RECEIPT,
        OTHER,
        UNCLEAR
    }
}
