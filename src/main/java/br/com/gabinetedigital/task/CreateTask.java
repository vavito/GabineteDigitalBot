package br.com.gabinetedigital.task;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.UUID;
public record CreateTask(@NotNull UUID requestId, UUID businessId,
    @NotBlank @Size(max=500) String description, @NotNull Priority priority, Instant dueAt) {}

