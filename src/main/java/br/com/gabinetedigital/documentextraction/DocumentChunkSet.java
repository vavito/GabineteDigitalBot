package br.com.gabinetedigital.documentextraction;

import java.util.List;

public record DocumentChunkSet(List<DocumentTextChunk> chunks, List<Integer> omittedPages) {
    public DocumentChunkSet {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
        omittedPages = omittedPages == null ? List.of() : List.copyOf(omittedPages);
    }
}
