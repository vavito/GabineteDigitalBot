package br.com.gabinetedigital.conversation;

import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.conversation")
public record ConversationProperties(
    @Min(1) @Max(20) int historyTurns,
    @Min(1000) @Max(100000) int historyMaxCharacters,
    @Min(256) @Max(20000) int toolContextMaxCharacters) {}
