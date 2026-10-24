package br.com.gabinetedigital.telegram;

import java.util.UUID;

/** Result of converting one durable Telegram update into an assistant reply delivery. */
public record TelegramMessageProcessingResult(
    UUID jobId,
    UUID assistantRequestId,
    UUID deliveryId,
    String assistantStatus
) {
}
