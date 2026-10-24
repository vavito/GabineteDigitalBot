package br.com.gabinetedigital.integration.google;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.google.oauth")
public record GoogleOAuthProperties(
    boolean enabled,
    String clientId,
    String clientSecret,
    String redirectUri,
    String startToken,
    String encryptionKeyBase64,
    String allowedEmail,
    long stateTtlSeconds
) {
    public boolean configured() {
        return enabled && present(clientId) && present(clientSecret) && present(redirectUri)
            && present(startToken) && present(encryptionKeyBase64);
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
