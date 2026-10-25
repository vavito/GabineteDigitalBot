package br.com.gabinetedigital.documentextraction;

import java.util.List;

/** Compact, context-aware findings from an image; never stores a full OCR transcript. */
public record ImageAnalysisResult(String visualSummary, String responseToRequest,
                                  List<Fact> extractedFacts, List<String> uncertainPoints) {
    public ImageAnalysisResult {
        extractedFacts = extractedFacts == null ? List.of() : List.copyOf(extractedFacts);
        uncertainPoints = uncertainPoints == null ? List.of() : List.copyOf(uncertainPoints);
    }

    public record Fact(String label, String value) {}
}
