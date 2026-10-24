package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.documentextraction.DocumentExtractionGateway;
import br.com.gabinetedigital.documentextraction.DocumentExtractionProperties;
import br.com.gabinetedigital.documentextraction.DocumentAnalysisGateway;
import br.com.gabinetedigital.documentextraction.DocumentAnalysisProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties({AiProperties.class,AiCostProperties.class,AudioTranscriptionProperties.class,
    DocumentExtractionProperties.class,DocumentAnalysisProperties.class})
public class AiConfiguration {
    @Bean
    @Primary
    LlmGateway llmGateway(AiProperties properties, ObjectMapper mapper) {
        if (properties.provider().equals("simulated")) return new SimulatedLlmGateway(mapper);
        if (properties.apiKey() == null || properties.apiKey().isBlank())
            throw new IllegalStateException("Configure OPENAI_API_KEY para ativar o provedor OpenAI.");
        var client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(properties.timeoutSeconds()))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        return new OpenAiLlmGateway(client, URI.create("https://api.openai.com/v1/responses"), properties, mapper);
    }

    @Bean("audioLlmGateway")
    @ConditionalOnProperty(prefix = "app.attachments.transcription", name = "enabled", havingValue = "true")
    LlmGateway audioLlmGateway(AiProperties properties, ObjectMapper mapper) {
        if (properties.apiKey() == null || properties.apiKey().isBlank())
            throw new IllegalStateException("Configure OPENAI_API_KEY para processar mensagens de áudio.");
        var client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(properties.timeoutSeconds()))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        return new OpenAiLlmGateway(client, URI.create("https://api.openai.com/v1/responses"), properties, mapper);
    }

    @Bean("documentExtractionLlmGateway")
    @ConditionalOnProperty(prefix = "app.attachments.document-extraction", name = "enabled", havingValue = "true")
    LlmGateway documentExtractionLlmGateway(AiProperties properties, ObjectMapper mapper) {
        if (properties.apiKey() == null || properties.apiKey().isBlank())
            throw new IllegalStateException("Configure OPENAI_API_KEY para processar comprovantes.");
        var client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(properties.timeoutSeconds()))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        return new OpenAiLlmGateway(client, URI.create("https://api.openai.com/v1/responses"), properties, mapper);
    }

    @Bean
    @ConditionalOnProperty(prefix = "app.attachments.document-extraction", name = "enabled", havingValue = "true")
    DocumentExtractionGateway documentExtractionGateway(AiProperties properties, AiUsageService usageService,
                                                       ObjectMapper mapper) {
        if (properties.apiKey() == null || properties.apiKey().isBlank())
            throw new IllegalStateException("Configure OPENAI_API_KEY para extrair dados de comprovantes.");
        var client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(properties.timeoutSeconds()))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        return new OpenAiDocumentExtractionGateway(client, properties, usageService, mapper);
    }

    @Bean
    @ConditionalOnProperty(prefix = "app.attachments.document-analysis", name = "enabled", havingValue = "true")
    DocumentAnalysisGateway documentAnalysisGateway(AiProperties properties, AiUsageService usageService,
                                                    ObjectMapper mapper) {
        if (properties.apiKey() == null || properties.apiKey().isBlank())
            throw new IllegalStateException("Configure OPENAI_API_KEY para analisar documentos PDF.");
        var client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(properties.timeoutSeconds()))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        return new OpenAiDocumentAnalysisGateway(client, properties, usageService, mapper);
    }
}
