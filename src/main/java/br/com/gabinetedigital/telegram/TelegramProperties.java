package br.com.gabinetedigital.telegram;

import jakarta.validation.constraints.AssertTrue;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.telegram")
public record TelegramProperties(boolean enabled, String botToken, String allowedUserId, String webhookSecret) {
    @AssertTrue(message = "Com Telegram ativo, configure TELEGRAM_BOT_TOKEN, TELEGRAM_ALLOWED_USER_ID e um TELEGRAM_WEBHOOK_SECRET válido.")
    public boolean isConfigurationValidWhenEnabled() {
        if (!enabled) return true;
        if (botToken == null || botToken.isBlank()
            || allowedUserId == null || allowedUserId.isBlank()
            || webhookSecret == null || !webhookSecret.matches("[A-Za-z0-9_-]{1,256}")) return false;
        try {
            return Long.parseLong(allowedUserId) > 0;
        } catch (NumberFormatException invalidUserId) {
            return false;
        }
    }

    public long requiredAllowedUserId() {
        return Long.parseLong(allowedUserId);
    }

    public boolean requiredAllowedUserIdEquals(long userId) {
        return requiredAllowedUserId() == userId;
    }
}
