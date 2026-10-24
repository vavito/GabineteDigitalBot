package br.com.gabinetedigital.telegram;

public record TelegramApprovalCallback(long updateId, long userId, long chatId, long messageId,
                                      String callbackQueryId, String data) {}
