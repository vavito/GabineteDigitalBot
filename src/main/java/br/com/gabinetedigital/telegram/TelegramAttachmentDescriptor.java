package br.com.gabinetedigital.telegram;

public record TelegramAttachmentDescriptor(
    String fileId,
    TelegramAttachmentKind kind,
    String fileName,
    String mimeType,
    Long declaredSizeBytes,
    Integer durationSeconds,
    String caption
) {
}
