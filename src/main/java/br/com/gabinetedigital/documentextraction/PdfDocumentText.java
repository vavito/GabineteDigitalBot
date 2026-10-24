package br.com.gabinetedigital.documentextraction;

import java.util.List;

/** In-memory PDF text and coverage metadata. The extracted text is never persisted. */
public record PdfDocumentText(int totalPages, List<PdfPageText> readablePages,
                              List<Integer> skippedPages, boolean truncated) {
    public PdfDocumentText {
        readablePages = readablePages == null ? List.of() : List.copyOf(readablePages);
        skippedPages = skippedPages == null ? List.of() : List.copyOf(skippedPages);
    }
}
