package br.com.gabinetedigital.documentextraction;

import jakarta.validation.constraints.AssertTrue;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.attachments.document-analysis")
public record DocumentAnalysisProperties(boolean enabled, int maxPages, int maxChunkCharacters, int maxChunks,
                                          int maxCharactersPerPage, int maxExtractedCharacters) {
    @AssertTrue(message = "Limites de análise de PDF inválidos.")
    public boolean hasSupportedLimits() {
        return maxPages >= 1 && maxPages <= 50
            && maxChunkCharacters >= 2_000 && maxChunkCharacters <= 30_000
            && maxChunks >= 1 && maxChunks <= 20
            && maxCharactersPerPage >= maxChunkCharacters && maxCharactersPerPage <= 100_000
            && maxExtractedCharacters >= maxChunkCharacters && maxExtractedCharacters <= 500_000;
    }
}
