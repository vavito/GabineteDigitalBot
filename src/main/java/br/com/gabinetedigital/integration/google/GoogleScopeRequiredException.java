package br.com.gabinetedigital.integration.google;

public class GoogleScopeRequiredException extends RuntimeException {
    public GoogleScopeRequiredException(String scope) {
        super("A autorização Google precisa ser renovada para incluir a permissão " + scope + ".");
    }
}
