package br.com.gabinetedigital.documentextraction;

import java.util.List;

/** Bounded text block with original PDF page numbers retained for citations. */
public record DocumentTextChunk(int firstPage, int lastPage, List<Integer> pages, String text) {
    public DocumentTextChunk {
        pages = pages == null ? List.of() : List.copyOf(pages);
    }
}
