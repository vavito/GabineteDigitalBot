package br.com.gabinetedigital.telegram;

public class TelegramAttachmentException extends RuntimeException {
    private final boolean permanent;

    public TelegramAttachmentException(String message, boolean permanent) {
        super(message);
        this.permanent = permanent;
    }

    public TelegramAttachmentException(String message, boolean permanent, Throwable cause) {
        super(message, cause);
        this.permanent = permanent;
    }

    public boolean permanent() {
        return permanent;
    }
}
