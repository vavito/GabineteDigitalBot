package br.com.gabinetedigital.ai;

import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.ai")
public record AiProperties(
    @NotBlank @Pattern(regexp="simulated|openai") String provider,
    @NotBlank String model,
    @NotBlank @Pattern(regexp="none|low|medium|high|xhigh") String effort,
    String apiKey,
    @Min(1) @Max(10) int maxCalls,
    @Min(256) @Max(65536) int maxOutputTokens,
    @Min(1000) @Max(200000) long maxTotalTokens,
    @Min(1) @Max(120) int timeoutSeconds) {
    @Override public String toString() {
        return "AiProperties[provider="+provider+", model="+model+", effort="+effort+", apiKey=REDACTED]";
    }
}
