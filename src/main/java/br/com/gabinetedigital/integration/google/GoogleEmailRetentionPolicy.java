package br.com.gabinetedigital.integration.google;

import java.time.Duration;
import java.time.Instant;

/** Retention period approved for Gmail excerpts and derived text kept by the application. */
public final class GoogleEmailRetentionPolicy {
    public static final Duration RETENTION = Duration.ofDays(7);
    public static final String EXPIRED_MARKER = "[Conteúdo relacionado a e-mail removido após 7 dias.]";

    private GoogleEmailRetentionPolicy() {}

    public static Instant expiresAt(Instant storedAt) {
        return storedAt.plus(RETENTION);
    }
}
