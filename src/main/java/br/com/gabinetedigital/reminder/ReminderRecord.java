package br.com.gabinetedigital.reminder;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

public record ReminderRecord(
    UUID id,
    String description,
    LocalDateTime dueAt,
    String timeZone,
    ReminderStatus status,
    Instant createdAt,
    Instant updatedAt
) {}
