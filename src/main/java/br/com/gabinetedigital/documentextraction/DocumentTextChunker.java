package br.com.gabinetedigital.documentextraction;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Splits extracted PDF text into bounded blocks without losing original page numbers. */
@Component
public class DocumentTextChunker {
    private final DocumentAnalysisProperties properties;

    public DocumentTextChunker(DocumentAnalysisProperties properties) {
        this.properties = properties;
    }

    public DocumentChunkSet chunk(PdfDocumentText document) {
        List<DocumentTextChunk> chunks = new ArrayList<>();
        List<Integer> omittedPages = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        List<Integer> currentPages = new ArrayList<>();

        for (int pageIndex = 0; pageIndex < document.readablePages().size(); pageIndex++) {
            PdfPageText page = document.readablePages().get(pageIndex);
            String pageText = "[Página " + page.pageNumber() + "]\n" + page.text() + "\n\n";
            if (pageText.length() > properties.maxChunkCharacters()) {
                omittedPages.add(page.pageNumber());
                continue;
            }

            if (current.length() + pageText.length() > properties.maxChunkCharacters() && !current.isEmpty()) {
                addChunk(chunks, current, currentPages);
                current = new StringBuilder();
                currentPages = new ArrayList<>();
            }
            if (chunks.size() >= properties.maxChunks()) {
                omittedPages.add(page.pageNumber());
                for (int rest = pageIndex + 1; rest < document.readablePages().size(); rest++)
                    omittedPages.add(document.readablePages().get(rest).pageNumber());
                break;
            }
            current.append(pageText);
            currentPages.add(page.pageNumber());
        }
        if (!current.isEmpty()) addChunk(chunks, current, currentPages);
        return new DocumentChunkSet(chunks, omittedPages);
    }

    private static void addChunk(List<DocumentTextChunk> chunks, StringBuilder content, List<Integer> pages) {
        if (content.isEmpty() || pages.isEmpty()) return;
        chunks.add(new DocumentTextChunk(pages.getFirst(), pages.getLast(), pages, content.toString()));
    }
}
