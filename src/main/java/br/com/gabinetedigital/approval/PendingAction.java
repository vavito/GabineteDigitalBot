package br.com.gabinetedigital.approval;

import java.time.Instant;
import java.util.UUID;

/** Immutable identity and payload for an action awaiting an explicit human decision. */
public record PendingAction(
    UUID id,
    UUID sourceRequestId,
    long userId,
    String actionName,
    String parametersJson,
    String parametersSha256,
    PendingActionStatus status,
    Instant createdAt,
    Instant expiresAt,
    Instant resolvedAt
) {}
