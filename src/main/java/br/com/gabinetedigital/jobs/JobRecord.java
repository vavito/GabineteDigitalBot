package br.com.gabinetedigital.jobs;

import java.time.Instant;
import java.util.UUID;

public record JobRecord(
    UUID id,
    String type,
    String payload,
    JobStatus status,
    Instant availableAt,
    int attemptCount,
    int maxAttempts,
    Instant lockedUntil,
    String claimedBy,
    UUID claimToken,
    String lastError,
    Instant createdAt,
    Instant updatedAt
) {}
