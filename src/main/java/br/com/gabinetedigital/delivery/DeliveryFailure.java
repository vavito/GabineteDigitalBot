package br.com.gabinetedigital.delivery;

public class DeliveryFailure extends RuntimeException {
    public enum Certainty { RETRYABLE, PERMANENT, UNCERTAIN }

    private final Certainty certainty;

    public DeliveryFailure(Certainty certainty, String message) {
        super(message);
        this.certainty = certainty;
    }

    public DeliveryFailure(Certainty certainty, String message, Throwable cause) {
        super(message, cause);
        this.certainty = certainty;
    }

    public Certainty certainty() {
        return certainty;
    }
}
