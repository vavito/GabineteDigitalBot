package br.com.gabinetedigital.integration.google;

import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GoogleOAuthServiceTests {
    @Test
    void acceptsCanonicalEmailScopeAndPersistsEncryptedCredentials() {
        var fixture = new Fixture();
        fixture.tokenResponse("openid https://www.googleapis.com/auth/userinfo.email "
            + GoogleOAuthService.GMAIL_READ_SCOPE + " " + GoogleOAuthService.CALENDAR_EVENTS_SCOPE);
        fixture.server.expect(requestTo("https://openidconnect.googleapis.com/v1/userinfo"))
            .andRespond(withSuccess("""
                {"sub":"test-subject","email":"client@example.com","email_verified":true}
                """, MediaType.APPLICATION_JSON));

        fixture.oauth.completeAuthorization("test-state", "test-code", null);

        verify(fixture.connections).save(eq("test-subject"), eq("client@example.com"),
            argThat(value -> !value.contains("test-access")),
            argThat(value -> !value.contains("test-refresh")), any(Instant.class),
            contains("email"), any(Instant.class));
        fixture.server.verify();
    }

    @Test
    void rejectsAuthorizationWithoutGmailPermission() {
        var fixture = new Fixture();
        fixture.tokenResponse("openid https://www.googleapis.com/auth/userinfo.email "
            + GoogleOAuthService.CALENDAR_EVENTS_SCOPE);

        assertThatThrownBy(() -> fixture.oauth.completeAuthorization("test-state", "test-code", null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("As permissões necessárias não foram concedidas.");

        verifyNoInteractions(fixture.connections);
        fixture.server.verify();
    }

    private static class Fixture {
        final GoogleOAuthStateRepository states = mock(GoogleOAuthStateRepository.class);
        final GoogleConnectionRepository connections = mock(GoogleConnectionRepository.class);
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        final GoogleOAuthService oauth;

        Fixture() {
            var properties = new GoogleOAuthProperties(true, "test-client", "test-secret",
                "https://example.com/callback", "test-start-token",
                Base64.getEncoder().encodeToString(new byte[32]), "", 600);
            var cipher = new GoogleTokenCipher(properties);
            when(states.consume(anyString(), any(Instant.class))).thenReturn(Optional.of(
                new GoogleOAuthStateRepository.StoredState(cipher.encrypt("test-verifier"))));
            when(connections.find()).thenReturn(Optional.empty());
            oauth = new GoogleOAuthService(properties, states, connections, cipher, builder);
        }

        void tokenResponse(String scopes) {
            server.expect(requestTo("https://oauth2.googleapis.com/token"))
                .andRespond(withSuccess("""
                    {"access_token":"test-access","refresh_token":"test-refresh",
                     "expires_in":3600,"scope":"%s"}
                    """.formatted(scopes), MediaType.APPLICATION_JSON));
        }
    }
}
