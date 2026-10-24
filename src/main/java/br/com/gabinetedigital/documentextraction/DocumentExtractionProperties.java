package br.com.gabinetedigital.documentextraction;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.attachments.document-extraction")
public record DocumentExtractionProperties(boolean enabled) {
}
