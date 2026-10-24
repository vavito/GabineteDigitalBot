package br.com.gabinetedigital.telegram;

public interface TelegramCallbackAnswerGateway {
    void answerCallback(String callbackQueryId, String text);
}
