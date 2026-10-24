package br.com.gabinetedigital.documentextraction;

/** Safe error that may be shown to the user without exposing provider or document content. */
public class DocumentAnalysisException extends RuntimeException {
    public DocumentAnalysisException(String message) {
        super(message);
    }

    public DocumentAnalysisException(String message, Throwable cause) {
        super(message, cause);
    }
}
