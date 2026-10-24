package br.com.gabinetedigital.telegram;

import java.util.UUID;

/** Queue payload references metadata persisted at webhook-ack time; it excludes Telegram file tokens. */
public record TelegramAttachmentJob(UUID attachmentId) {
}
