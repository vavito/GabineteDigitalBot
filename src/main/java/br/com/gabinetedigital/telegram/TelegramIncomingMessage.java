package br.com.gabinetedigital.telegram;

/** Minimal normalized payload stored for asynchronous message handling. */
public record TelegramIncomingMessage(long updateId, long userId, long chatId, long messageId, String text) {
}
