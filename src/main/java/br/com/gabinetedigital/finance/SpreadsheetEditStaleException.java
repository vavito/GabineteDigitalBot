package br.com.gabinetedigital.finance;

/** The approved edit no longer targets the same spreadsheet state captured with the proposal. */
public class SpreadsheetEditStaleException extends IllegalArgumentException {
    public SpreadsheetEditStaleException(String message) {
        super(message);
    }
}
