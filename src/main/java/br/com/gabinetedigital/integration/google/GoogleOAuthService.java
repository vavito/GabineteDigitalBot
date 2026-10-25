package br.com.gabinetedigital.integration.google;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

/** Owns the single-client offline OAuth connection and refreshes credentials for background API calls. */
@Service
public class GoogleOAuthService {
    private static final String AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";
    private static final String USERINFO_ENDPOINT = "https://openidconnect.googleapis.com/v1/userinfo";
    private static final String REVOCATION_ENDPOINT = "https://oauth2.googleapis.com/revoke";
    public static final String GMAIL_READ_SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
    public static final String CALENDAR_EVENTS_SCOPE = "https://www.googleapis.com/auth/calendar.events.owned";
    public static final String DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file";
    public static final String TASKS_SCOPE = "https://www.googleapis.com/auth/tasks";
    private static final List<String> SCOPES = List.of("openid", "email", GMAIL_READ_SCOPE, CALENDAR_EVENTS_SCOPE,
        DRIVE_FILE_SCOPE, TASKS_SCOPE);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ParameterizedTypeReference<Map<String, Object>> TOKEN_BODY = new ParameterizedTypeReference<>() {};

    public record AuthorizationLink(String authorizationUrl, Instant expiresAt) {}
    public record ConnectionStatus(boolean configured, boolean connected, String email,
                                   List<String> grantedScopes, Instant connectedAt) {}

    private final GoogleOAuthProperties properties;
    private final GoogleOAuthStateRepository states;
    private final GoogleConnectionRepository connections;
    private final GoogleTokenCipher cipher;
    private final RestClient restClient;

    public GoogleOAuthService(GoogleOAuthProperties properties, GoogleOAuthStateRepository states,
                              GoogleConnectionRepository connections, GoogleTokenCipher cipher,
                              RestClient.Builder restClientBuilder) {
        this.properties = properties;
        this.states = states;
        this.connections = connections;
        this.cipher = cipher;
        this.restClient = restClientBuilder.build();
    }

    public AuthorizationLink startAuthorization() {
        requireConfigured();
        Instant now = Instant.now();
        long ttlSeconds = Math.max(60, Math.min(properties.stateTtlSeconds(), 900));
        Instant expiresAt = now.plusSeconds(ttlSeconds);
        String state = randomToken(32);
        String verifier = randomToken(48);
        states.save(sha256(state), cipher.encrypt(verifier), expiresAt, now);

        var builder = UriComponentsBuilder.fromUriString(AUTHORIZATION_ENDPOINT)
            .queryParam("client_id", properties.clientId())
            .queryParam("redirect_uri", properties.redirectUri())
            .queryParam("response_type", "code")
            .queryParam("scope", String.join(" ", SCOPES))
            .queryParam("access_type", "offline")
            .queryParam("include_granted_scopes", "true")
            .queryParam("prompt", "consent select_account")
            .queryParam("state", state)
            .queryParam("code_challenge", sha256Url(verifier))
            .queryParam("code_challenge_method", "S256");
        if (properties.allowedEmail() != null && !properties.allowedEmail().isBlank())
            builder.queryParam("login_hint", properties.allowedEmail().strip());
        return new AuthorizationLink(builder.encode(StandardCharsets.UTF_8).build().toUriString(), expiresAt);
    }

    public void completeAuthorization(String state, String code, String error) {
        requireConfigured();
        if (state == null || state.isBlank()) throw new IllegalArgumentException("Estado OAuth ausente.");
        var storedState = states.consume(sha256(state), Instant.now())
            .orElseThrow(() -> new IllegalArgumentException("Autorização Google expirada ou inválida."));
        if (error != null && !error.isBlank()) throw new IllegalArgumentException("Autorização Google não aprovada.");
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Código de autorização ausente.");

        String verifier = cipher.decrypt(storedState.verifierEncrypted());
        Map<String, Object> tokenResponse = exchangeAuthorizationCode(code, verifier);
        String accessToken = requiredString(tokenResponse, "access_token");
        String refreshToken = optionalString(tokenResponse, "refresh_token");
        String grantedScopes = optionalString(tokenResponse, "scope");
        if (grantedScopes == null) grantedScopes = String.join(" ", SCOPES);
        Set<String> granted = new LinkedHashSet<>(List.of(grantedScopes.split("\\s+")));
        // Google can return the canonical userinfo scope instead of its OpenID shorthand.
        if (granted.contains("https://www.googleapis.com/auth/userinfo.email")) granted.add("email");
        if (!granted.containsAll(SCOPES)) throw new IllegalArgumentException("As permissões necessárias não foram concedidas.");

        JsonNode identity = restClient.get().uri(USERINFO_ENDPOINT)
            .headers(headers -> headers.setBearerAuth(accessToken))
            .retrieve().body(JsonNode.class);
        String subject = identity == null ? null : identity.path("sub").asString(null);
        String email = identity == null ? null : identity.path("email").asString(null);
        boolean emailVerified = identity != null && identity.path("email_verified").asBoolean(false);
        if (subject == null || subject.isBlank() || email == null || email.isBlank() || !emailVerified)
            throw new IllegalArgumentException("Não foi possível confirmar a conta Google autorizada.");
        if (properties.allowedEmail() != null && !properties.allowedEmail().isBlank()
            && !properties.allowedEmail().equalsIgnoreCase(email))
            throw new IllegalArgumentException("A conta Google autorizada não corresponde à conta permitida.");

        // Google may omit refresh_token on repeat consent. Reuse one only for the same Google subject;
        // never pair a previous account's credential with a different account identity.
        var previous = connections.find()
            .filter(GoogleConnectionRepository.StoredConnection::connected)
            .filter(connection -> connection.subject().equals(subject));
        String encryptedRefreshToken = refreshToken == null
            ? previous.map(GoogleConnectionRepository.StoredConnection::refreshTokenEncrypted).orElse(null)
            : cipher.encrypt(refreshToken);
        if (encryptedRefreshToken == null || encryptedRefreshToken.isBlank())
            throw new IllegalArgumentException("O Google não retornou autorização offline; tente conectar novamente.");

        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(number(tokenResponse.get("expires_in"), 3600));
        connections.save(subject, email, cipher.encrypt(accessToken), encryptedRefreshToken,
            expiresAt, String.join(" ", granted), now);
    }

    public String accessToken() {
        requireConfigured();
        GoogleConnectionRepository.StoredConnection connection = connections.find()
            .filter(GoogleConnectionRepository.StoredConnection::connected)
            .orElseThrow(GoogleAuthorizationRequiredException::new);
        if (connection.accessTokenEncrypted() != null && connection.expiresAt() != null
            && connection.expiresAt().isAfter(Instant.now().plusSeconds(90)))
            return cipher.decrypt(connection.accessTokenEncrypted());
        return refresh(connection);
    }

    /** Returns a token only when the connected account granted the requested least-privilege scope. */
    public String accessToken(String requiredScope) {
        Objects.requireNonNull(requiredScope, "requiredScope");
        GoogleConnectionRepository.StoredConnection connection = connections.find()
            .filter(GoogleConnectionRepository.StoredConnection::connected)
            .orElseThrow(GoogleAuthorizationRequiredException::new);
        if (!Set.of(connection.scopes().split("\\s+")).contains(requiredScope))
            throw new GoogleScopeRequiredException(requiredScope);
        return accessToken();
    }

    public ConnectionStatus status() {
        Optional<GoogleConnectionRepository.StoredConnection> connection = connections.find()
            .filter(GoogleConnectionRepository.StoredConnection::connected);
        if (connection.isEmpty()) return new ConnectionStatus(properties.configured(), false, null, List.of(), null);
        GoogleConnectionRepository.StoredConnection value = connection.get();
        return new ConnectionStatus(properties.configured(), true, value.email(),
            List.of(value.scopes().split("\\s+")), value.connectedAt());
    }

    public void markAuthorizationRequired() {
        connections.markDisconnected(Instant.now());
    }

    public void disconnect() {
        requireConfigured();
        var connection = connections.find().filter(GoogleConnectionRepository.StoredConnection::connected);
        if (connection.isEmpty()) return;
        String refreshToken = cipher.decrypt(connection.get().refreshTokenEncrypted());
        try {
            var form = new LinkedMultiValueMap<String, String>();
            form.add("token", refreshToken);
            restClient.post().uri(REVOCATION_ENDPOINT).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form).retrieve().toBodilessEntity();
        } catch (RuntimeException ignored) {
            // Local credentials are still removed even when Google's revocation endpoint is unavailable.
        }
        connections.markDisconnected(Instant.now());
    }

    private String refresh(GoogleConnectionRepository.StoredConnection connection) {
        String refreshToken = cipher.decrypt(connection.refreshTokenEncrypted());
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        form.add("refresh_token", refreshToken);
        form.add("grant_type", "refresh_token");
        try {
            Map<String, Object> response = restClient.post().uri(TOKEN_ENDPOINT)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                .retrieve().body(TOKEN_BODY);
            if (response == null) throw new GoogleIntegrationException();
            String accessToken = requiredString(response, "access_token");
            String rotatedRefreshToken = optionalString(response, "refresh_token");
            Instant now = Instant.now();
            Instant expiresAt = now.plusSeconds(number(response.get("expires_in"), 3600));
            connections.updateAccessToken(cipher.encrypt(accessToken),
                rotatedRefreshToken == null ? null : cipher.encrypt(rotatedRefreshToken), expiresAt, now);
            return accessToken;
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 400 && failure.getResponseBodyAsString().contains("invalid_grant")) {
                connections.markDisconnected(Instant.now());
                throw new GoogleAuthorizationRequiredException();
            }
            throw new GoogleIntegrationException();
        } catch (GoogleAuthorizationRequiredException | GoogleIntegrationException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GoogleIntegrationException();
        }
    }

    private Map<String, Object> exchangeAuthorizationCode(String code, String verifier) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        form.add("code", code);
        form.add("code_verifier", verifier);
        form.add("grant_type", "authorization_code");
        form.add("redirect_uri", properties.redirectUri());
        try {
            Map<String, Object> response = restClient.post().uri(TOKEN_ENDPOINT)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                .retrieve().body(TOKEN_BODY);
            if (response == null) throw new GoogleIntegrationException();
            return response;
        } catch (RuntimeException failure) {
            throw new GoogleIntegrationException();
        }
    }

    private void requireConfigured() {
        if (!properties.configured()) throw new GoogleOAuthNotConfiguredException();
    }

    private static String requiredString(Map<String, Object> values, String key) {
        String result = optionalString(values, key);
        if (result == null) throw new GoogleIntegrationException();
        return result;
    }

    private static String optionalString(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    private static long number(Object value, long fallback) {
        return value instanceof Number number && number.longValue() > 0 ? number.longValue() : fallback;
    }

    private static String randomToken(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String sha256(String value) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 indisponível.");
        }
    }

    private static String sha256Url(String value) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 indisponível.");
        }
    }
}
