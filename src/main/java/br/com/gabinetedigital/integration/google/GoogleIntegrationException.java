package br.com.gabinetedigital.integration.google;

public class GoogleIntegrationException extends RuntimeException {
    public GoogleIntegrationException() {
        super("Falha ao consultar a integração Google.");
    }
}
