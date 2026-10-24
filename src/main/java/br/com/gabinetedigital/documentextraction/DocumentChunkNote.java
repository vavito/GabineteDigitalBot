package br.com.gabinetedigital.documentextraction;

import java.util.List;

/** Short, transient findings mapped from one bounded page chunk. */
public record DocumentChunkNote(String summary, List<PageFinding> findings, List<Integer> pages) {
    public DocumentChunkNote {
        findings = findings == null ? List.of() : List.copyOf(findings);
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    public record PageFinding(int pageNumber, String text) {
    }
}
