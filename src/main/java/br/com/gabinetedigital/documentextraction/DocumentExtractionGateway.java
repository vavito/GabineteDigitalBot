package br.com.gabinetedigital.documentextraction;

import java.util.UUID;

/** Extracts concise, context-relevant findings from any supported image. */
public interface DocumentExtractionGateway {
    ImageAnalysisResult analyze(UUID requestId, byte[] image, String mimeType, String userContext);
}
