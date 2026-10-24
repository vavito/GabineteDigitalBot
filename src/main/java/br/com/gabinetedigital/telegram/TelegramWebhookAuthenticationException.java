package br.com.gabinetedigital.telegram;

public class TelegramWebhookAuthenticationException extends RuntimeException {
    public TelegramWebhookAuthenticationException() {
        super("Webhook do Telegram nao autenticado.");
    }
}
