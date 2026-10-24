package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.documentextraction.DocumentAnalysisException;
import br.com.gabinetedigital.documentextraction.DocumentAnalysisGateway;
import br.com.gabinetedigital.documentextraction.DocumentAnalysisResult;
import br.com.gabinetedigital.documentextraction.DocumentChunkSet;
import br.com.gabinetedigital.documentextraction.DocumentTextChunker;
import br.com.gabinetedigital.documentextraction.PdfDocumentText;
import br.com.gabinetedigital.documentextraction.PdfTextExtractor;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Extracts bounded PDF text in memory, analyzes chunks and returns page-grounded findings. */
@Service
@ConditionalOnProperty(prefix = "app.attachments.document-analysis", name = "enabled", havingValue = "true")
public class TelegramPdfAnalysisProcessor {
    private final PdfTextExtractor extractor;
    private final DocumentTextChunker chunker;
    private final DocumentAnalysisGateway analysis;
    private final TelegramAttachmentRepository attachments;
    private final TelegramMessageWorker messages;

    public TelegramPdfAnalysisProcessor(PdfTextExtractor extractor, DocumentTextChunker chunker,
                                       DocumentAnalysisGateway analysis, TelegramAttachmentRepository attachments,
                                       TelegramMessageWorker messages) {
        this.extractor = extractor;
        this.chunker = chunker;
        this.analysis = analysis;
        this.attachments = attachments;
        this.messages = messages;
    }

    public void process(TelegramAttachmentRecord attachment, byte[] pdf) {
        try {
            PdfDocumentText document = extractor.extract(pdf);
            DocumentChunkSet chunks = chunker.chunk(document);
            if (chunks.chunks().isEmpty())
                throw new DocumentAnalysisException("Não encontrei páginas com texto pesquisável suficiente para analisar.");
            String request = attachments.caption(attachment.id()).orElse("");
            DocumentAnalysisResult result = analysis.analyze(UUID.randomUUID(), request, document, chunks);
            messages.enqueueDocumentAnalysis(attachment, format(result, request));
        } catch (DocumentAnalysisException failure) {
            messages.enqueueDocumentAnalysisFailure(attachment, failure.getMessage());
        } catch (RuntimeException failure) {
            // Never expose provider errors, PDF text or extracted findings in logs or user-facing failures.
            messages.enqueueDocumentAnalysisFailure(attachment,
                "Não consegui analisar este PDF. Confira se o arquivo permite selecionar texto e tente novamente.");
        }
    }

    private static String format(DocumentAnalysisResult result, String request) {
        StringBuilder output = new StringBuilder();
        output.append("Analisei o PDF (").append(result.totalPages()).append(" páginas).\n");
        output.append("Cobertura: ").append(result.analyzedPages().size()).append(" de ")
            .append(result.totalPages()).append(" páginas.");
        if (!result.omittedPages().isEmpty())
            output.append(" Leitura parcial; páginas não analisadas ou sem texto: ")
                .append(pageList(result.omittedPages())).append('.');
        output.append("\n\n");

        if (request != null && !request.isBlank()) {
            output.append("Resposta ao pedido:\n").append(result.answer());
            appendPages(output, result.answerPages());
            output.append("\n\n");
        }
        output.append("Resumo:\n").append(result.summary());
        appendPages(output, result.summaryPages());
        if (!result.findings().isEmpty()) {
            output.append("\n\nPontos principais:\n");
            for (var finding : result.findings()) {
                output.append("• ").append(finding.text());
                appendPages(output, finding.pages());
                output.append('\n');
            }
        }
        if (!result.omittedPages().isEmpty())
            output.append("\nA análise cobre somente as páginas indicadas como lidas; não tirei conclusões das páginas omitidas.");
        return output.toString().strip();
    }

    private static void appendPages(StringBuilder output, List<Integer> pages) {
        if (pages == null || pages.isEmpty()) return;
        output.append(" (p. ").append(pageList(pages)).append(')');
    }

    private static String pageList(List<Integer> pages) {
        List<Integer> distinct = new ArrayList<>(pages.stream().distinct().sorted().toList());
        List<String> ranges = new ArrayList<>();
        for (int index = 0; index < distinct.size();) {
            int start = distinct.get(index);
            int end = start;
            while (index + 1 < distinct.size() && distinct.get(index + 1) == end + 1) {
                index++;
                end = distinct.get(index);
            }
            ranges.add(start == end ? Integer.toString(start) : start + "–" + end);
            index++;
        }
        return String.join(", ", ranges);
    }
}
