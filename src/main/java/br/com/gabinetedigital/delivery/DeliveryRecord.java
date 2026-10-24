package br.com.gabinetedigital.delivery;

import java.time.Instant;
import java.util.UUID;

public record DeliveryRecord(
    UUID id,
    String idempotencyKey,
    String channel,
    String recipient,
    String content,
    String replyMarkupJson,
    DeliveryStatus status,
    Instant availableAt,
    int attemptCount,
    int maxAttempts,
    Instant lockedUntil,
    UUID claimToken,
    String providerMessageId,
    String lastError,
    Instant createdAt,
    Instant updatedAt,
    Instant expiresAt
) {}
