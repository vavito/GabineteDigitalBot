package br.com.gabinetedigital.telegram;

public enum TelegramIngressStatus {
    QUEUED,
    QUEUED_APPROVAL_CALLBACK,
    DUPLICATE,
    CONFLICTING_REPLAY,
    IGNORED_UNAUTHORIZED,
    IGNORED_UNSUPPORTED
}
