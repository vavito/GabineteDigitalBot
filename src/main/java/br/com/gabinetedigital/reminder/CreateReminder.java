package br.com.gabinetedigital.reminder;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.UUID;

public record CreateReminder(
    @NotNull UUID requestId,
    @NotBlank @Size(max = 500) String description,
    @NotNull LocalDateTime dueAt,
    @Size(max = 100) String timeZone
) {}
