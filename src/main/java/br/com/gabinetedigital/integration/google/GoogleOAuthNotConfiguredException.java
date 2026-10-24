package br.com.gabinetedigital.integration.google;

public class GoogleOAuthNotConfiguredException extends RuntimeException {
    public GoogleOAuthNotConfiguredException() {
        super("OAuth Google ainda não está configurado.");
    }
}
