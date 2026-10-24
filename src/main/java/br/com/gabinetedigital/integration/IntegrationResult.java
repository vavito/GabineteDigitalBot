package br.com.gabinetedigital.integration;

import java.util.Objects;

/** Valor retornado por um gateway externo sem esconder desconexões ou falhas. */
public record IntegrationResult<T>(IntegrationStatus status, T value, String message, boolean simulated) {
    public IntegrationResult {
        Objects.requireNonNull(status, "status");
        if (status == IntegrationStatus.AVAILABLE && value == null)
            throw new IllegalArgumentException("Uma consulta disponível precisa retornar um valor.");
        if (status != IntegrationStatus.AVAILABLE && value != null)
            throw new IllegalArgumentException("Uma fonte indisponível não pode retornar dados.");
        if (message == null || message.isBlank()) message = switch (status) {
            case AVAILABLE -> "Consulta concluída.";
            case DISCONNECTED -> "Integração desconectada.";
            case ERROR -> "Falha na integração.";
        };
    }

    public static <T> IntegrationResult<T> available(T value, String message, boolean simulated) {
        return new IntegrationResult<>(IntegrationStatus.AVAILABLE, Objects.requireNonNull(value), message, simulated);
    }

    public static <T> IntegrationResult<T> disconnected(String message) {
        return new IntegrationResult<>(IntegrationStatus.DISCONNECTED, null, message, false);
    }

    public static <T> IntegrationResult<T> disconnected(String message, boolean simulated) {
        return new IntegrationResult<>(IntegrationStatus.DISCONNECTED, null, message, simulated);
    }

    public static <T> IntegrationResult<T> error(String message) {
        return new IntegrationResult<>(IntegrationStatus.ERROR, null, message, false);
    }

    public static <T> IntegrationResult<T> error(String message, boolean simulated) {
        return new IntegrationResult<>(IntegrationStatus.ERROR, null, message, simulated);
    }
}
