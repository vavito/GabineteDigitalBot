package br.com.gabinetedigital.documentextraction;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

/** Extracts searchable text page by page while keeping memory use bounded. */
@Component
public class PdfTextExtractor {
    private final DocumentAnalysisProperties properties;

    public PdfTextExtractor(DocumentAnalysisProperties properties) {
        this.properties = properties;
    }

    public PdfDocumentText extract(byte[] pdf) {
        if (pdf == null || pdf.length == 0)
            throw new DocumentAnalysisException("O PDF está vazio.");

        try (PDDocument document = Loader.loadPDF(pdf)) {
            int pageCount = document.getNumberOfPages();
            if (pageCount < 1)
                throw new DocumentAnalysisException("Não encontrei páginas neste PDF.");
            if (pageCount > properties.maxPages())
                throw new DocumentAnalysisException("Este PDF tem " + pageCount + " páginas; o limite atual é "
                    + properties.maxPages() + ". Envie um trecho menor.");

            List<PdfPageText> readable = new ArrayList<>();
            List<Integer> skipped = new ArrayList<>();
            int extractedCharacters = 0;
            boolean truncated = false;

            for (int pageNumber = 1; pageNumber <= pageCount; pageNumber++) {
                if (extractedCharacters >= properties.maxExtractedCharacters()) {
                    for (int remaining = pageNumber; remaining <= pageCount; remaining++) skipped.add(remaining);
                    truncated = true;
                    break;
                }

                int remainingCapacity = Math.min(properties.maxCharactersPerPage(),
                    properties.maxExtractedCharacters() - extractedCharacters);
                BoundedWriter writer = new BoundedWriter(remainingCapacity);
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setStartPage(pageNumber);
                stripper.setEndPage(pageNumber);
                stripper.setSortByPosition(true);
                stripper.setLineSeparator("\n");
                stripper.writeText(document, writer);

                String text = writer.content().strip();
                if (writer.overflowed() || text.isBlank()) {
                    skipped.add(pageNumber);
                    truncated |= writer.overflowed();
                    continue;
                }
                readable.add(new PdfPageText(pageNumber, text));
                extractedCharacters += text.length();
            }

            if (readable.isEmpty())
                throw new DocumentAnalysisException("Não encontrei texto selecionável neste PDF. Envie uma versão pesquisável ou com OCR.");
            return new PdfDocumentText(pageCount, readable, skipped, truncated);
        } catch (InvalidPasswordException locked) {
            throw new DocumentAnalysisException("Este PDF está protegido por senha. Envie uma cópia desbloqueada.");
        } catch (IOException | RuntimeException failure) {
            if (failure instanceof DocumentAnalysisException safeFailure) throw safeFailure;
            throw new DocumentAnalysisException("Não consegui abrir este PDF. Confira se o arquivo está íntegro e envie novamente.");
        }
    }

    private static final class BoundedWriter extends Writer {
        private final int maximum;
        private final StringBuilder value = new StringBuilder();
        private boolean overflowed;

        private BoundedWriter(int maximum) {
            this.maximum = Math.max(1, maximum);
        }

        @Override
        public void write(char[] chars, int offset, int length) {
            int remaining = maximum - value.length();
            int accepted = Math.min(remaining, length);
            if (accepted > 0) value.append(chars, offset, accepted);
            if (accepted < length) overflowed = true;
        }

        @Override
        public void write(String text, int offset, int length) {
            int remaining = maximum - value.length();
            int accepted = Math.min(remaining, length);
            if (accepted > 0) value.append(text, offset, offset + accepted);
            if (accepted < length) overflowed = true;
        }

        @Override public void flush() { }
        @Override public void close() { }
        private String content() { return value.toString(); }
        private boolean overflowed() { return overflowed; }
    }
}
