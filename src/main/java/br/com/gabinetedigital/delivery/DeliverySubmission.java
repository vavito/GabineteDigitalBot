package br.com.gabinetedigital.delivery;

import java.time.Instant;

public record DeliverySubmission(
    String idempotencyKey,
    String channel,
    String recipient,
    String content,
    Instant availableAt,
    int maxAttempts,
    String replyMarkupJson,
    Instant expiresAt
) {
    public DeliverySubmission(String idempotencyKey, String channel, String recipient, String content,
                              Instant availableAt, int maxAttempts, String replyMarkupJson) {
        this(idempotencyKey, channel, recipient, content, availableAt, maxAttempts, replyMarkupJson, null);
    }
    public DeliverySubmission(String idempotencyKey, String channel, String recipient, String content, int maxAttempts) {
        this(idempotencyKey, channel, recipient, content, null, maxAttempts, null);
    }
    public DeliverySubmission(String idempotencyKey, String channel, String recipient, String content,
                              Instant availableAt, int maxAttempts) {
        this(idempotencyKey, channel, recipient, content, availableAt, maxAttempts, null);
    }
}
