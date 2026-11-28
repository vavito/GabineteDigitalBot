package br.com.gabinetedigital.expense;

/** A category must be clarified before any expense can be persisted. */
public class CategoryResolutionException extends IllegalArgumentException {
    public enum Reason { UNKNOWN, INACTIVE, AMBIGUOUS }
    private final Reason reason;
    public CategoryResolutionException(Reason reason,String message) {super(message);this.reason=reason;}
    public Reason reason() {return reason;}
}
