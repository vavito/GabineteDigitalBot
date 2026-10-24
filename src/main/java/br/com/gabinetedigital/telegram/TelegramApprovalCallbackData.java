package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.approval.ApprovalService.ApprovalDecision;
import java.util.Optional;
import java.util.UUID;

/** Compact callback format; authorization comes from the authenticated Telegram sender and stored owner ID. */
public record TelegramApprovalCallbackData(UUID actionId, ApprovalDecision decision) {
    public static String encode(UUID actionId, boolean approve) {
        return (approve ? "ap:" : "ca:") + actionId;
    }

    public static Optional<TelegramApprovalCallbackData> parse(String value) {
        if (value == null || value.length() > 64 || value.length() < 39) return Optional.empty();
        String prefix = value.substring(0, 3);
        ApprovalDecision decision = switch (prefix) {
            case "ap:" -> ApprovalDecision.APPROVE;
            case "ca:" -> ApprovalDecision.CANCEL;
            default -> null;
        };
        if (decision == null) return Optional.empty();
        try {
            return Optional.of(new TelegramApprovalCallbackData(UUID.fromString(value.substring(3)), decision));
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }
}
