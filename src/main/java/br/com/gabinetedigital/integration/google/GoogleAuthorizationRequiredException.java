package br.com.gabinetedigital.integration.google;

public class GoogleAuthorizationRequiredException extends RuntimeException {
    public GoogleAuthorizationRequiredException() {
        super("Autorização Google ausente ou precisa ser renovada.");
    }
}
