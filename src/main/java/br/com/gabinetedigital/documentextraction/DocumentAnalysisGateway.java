package br.com.gabinetedigital.documentextraction;

import java.util.UUID;

public interface DocumentAnalysisGateway {
    DocumentAnalysisResult analyze(UUID requestId, String userRequest, PdfDocumentText document,
                                   DocumentChunkSet chunks);
}
