package br.com.gabinetedigital.summary;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record SummaryRunRecord(
    UUID id,
    LocalDate summaryDate,
    String timeZone,
    UUID jobId,
    SummaryRunStatus status,
    String snapshotJson,
    String lastError,
    Instant createdAt,
    Instant updatedAt,
    Instant completedAt
) {}
