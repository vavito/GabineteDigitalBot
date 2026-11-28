package br.com.gabinetedigital.finance;

/** A spreadsheet export stopped because repeating it automatically could corrupt or duplicate financial data. */
public class SpreadsheetSyncException extends RuntimeException {
    public enum Outcome { CONFLICT, APPLIED_UNVERIFIED, UNKNOWN }

    private final Outcome outcome;

    public SpreadsheetSyncException(Outcome outcome, String message) {
        super(message);
        this.outcome = outcome;
    }

    public SpreadsheetSyncException(Outcome outcome, String message, Throwable cause) {
        super(message, cause);
        this.outcome = outcome;
    }

    public Outcome outcome() {
        return outcome;
    }
}
