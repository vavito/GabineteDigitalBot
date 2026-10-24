package br.com.gabinetedigital.telegram;

import java.time.Instant;
import java.util.UUID;

record TelegramAttachmentRecord(UUID id, String fileId, TelegramAttachmentKind kind, String originalFileName,
                                String declaredMimeType, Long declaredSizeBytes, Integer durationSeconds,
                                Instant receivedAt, Instant expiresAt, String status, String storageObjectPath,
                                long updateId, long userId, long chatId, long messageId) {
}
