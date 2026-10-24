package br.com.gabinetedigital.documentextraction;

import java.util.List;

public record DocumentAnalysisResult(String answer, List<Integer> answerPages,
                                     String summary, List<Integer> summaryPages,
                                     List<PageFinding> findings, List<Integer> analyzedPages,
                                     List<Integer> omittedPages, int totalPages) {
    public DocumentAnalysisResult {
        answerPages = answerPages == null ? List.of() : List.copyOf(answerPages);
        summaryPages = summaryPages == null ? List.of() : List.copyOf(summaryPages);
        findings = findings == null ? List.of() : List.copyOf(findings);
        analyzedPages = analyzedPages == null ? List.of() : List.copyOf(analyzedPages);
        omittedPages = omittedPages == null ? List.of() : List.copyOf(omittedPages);
    }

    public record PageFinding(String text, List<Integer> pages) {
        public PageFinding {
            pages = pages == null ? List.of() : List.copyOf(pages);
        }
    }
}
