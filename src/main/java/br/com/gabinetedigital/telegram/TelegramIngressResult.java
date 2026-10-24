package br.com.gabinetedigital.telegram;

import java.util.UUID;

public record TelegramIngressResult(TelegramIngressStatus status, Long updateId, UUID jobId) {
}
