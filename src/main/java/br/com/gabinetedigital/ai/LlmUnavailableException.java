package br.com.gabinetedigital.ai;

/** Sanitized provider failure; never expose provider payloads or credentials. */
public class LlmUnavailableException extends RuntimeException {
    public LlmUnavailableException(String message) { super(message); }
}
