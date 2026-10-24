package br.com.gabinetedigital.integration.gmail;

import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.google.GoogleAuthorizationRequiredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthNotConfiguredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

/** Reads recent inbox metadata and snippets only; message bodies, attachments, and sends are not exposed. */
@Component
public class GoogleGmailApiGateway implements GmailGateway {
    private static final String GMAIL_API = "https://gmail.googleapis.com/gmail/v1/users/me";
    private final GoogleOAuthService oauth;
    private final RestClient restClient;

    public GoogleGmailApiGateway(GoogleOAuthService oauth, RestClient.Builder builder) {
        this.oauth = oauth;
        this.restClient = builder.build();
    }

    @Override
    public IntegrationResult<List<GmailMessage>> listRecentMessages(GmailQuery query) {
        if (query == null) return IntegrationResult.error("Consulta do Gmail inválida.");
        try {
            String accessToken = oauth.accessToken();
            int maxResults = Math.min(query.maxResults(), 25);
            // Gmail accepts epoch seconds in after:/before: for timezone-independent date windows.
            String search = "in:inbox after:" + Math.max(0, query.receivedAtOrAfter().getEpochSecond() - 1)
                + " before:" + query.receivedBefore().getEpochSecond()
                + " -category:promotions -category:social -category:forums -label:spam -label:trash";
            var listUri = UriComponentsBuilder.fromUriString(GMAIL_API + "/messages")
                .queryParam("q", search).queryParam("maxResults", maxResults)
                .build().encode().toUri();
            JsonNode listResponse = restClient.get().uri(listUri)
                .headers(headers -> headers.setBearerAuth(accessToken))
                .retrieve().body(JsonNode.class);
            List<GmailMessage> messages = new ArrayList<>();
            if (listResponse == null || !listResponse.path("messages").isArray())
                return IntegrationResult.available(List.of(), "Nenhum e-mail recente encontrado na caixa de entrada.", false);
            for (JsonNode listed : listResponse.path("messages")) {
                String id = listed.path("id").asString("");
                if (id.isBlank()) continue;
                GmailMessage message = readMetadata(id, accessToken, query);
                if (message != null) messages.add(message);
            }
            return IntegrationResult.available(List.copyOf(messages), "Metadados de e-mails recentes consultados.", false);
        } catch (GoogleOAuthNotConfiguredException | GoogleAuthorizationRequiredException disconnected) {
            return IntegrationResult.disconnected("Conecte novamente a conta Google para consultar o Gmail.");
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 401) {
                oauth.markAuthorizationRequired();
                return IntegrationResult.disconnected("A autorização Google expirou; conecte novamente a conta.");
            }
            return IntegrationResult.error("Falha ao consultar mensagens recentes do Gmail.");
        } catch (RuntimeException failure) {
            return IntegrationResult.error("Falha ao consultar mensagens recentes do Gmail.");
        }
    }

    private GmailMessage readMetadata(String id, String accessToken, GmailQuery query) {
        // METADATA format omits the snippet. FULL plus a fields mask returns only headers and snippet,
        // without downloading message body parts or attachment metadata.
        var metadataUri = UriComponentsBuilder.fromUriString(GMAIL_API + "/messages/{id}")
                .queryParam("format", "full")
                .queryParam("fields", "id,threadId,internalDate,snippet,payload(headers(name,value))")
                .encode().buildAndExpand(id).toUri();
        JsonNode message = restClient.get().uri(metadataUri)
            .headers(headers -> headers.setBearerAuth(accessToken))
            .retrieve().body(JsonNode.class);
        if (message == null) return null;
        long receivedMillis = message.path("internalDate").asLong(0);
        if (receivedMillis <= 0) return null;
        Instant receivedAt = Instant.ofEpochMilli(receivedMillis);
        if (receivedAt.isBefore(query.receivedAtOrAfter()) || !receivedAt.isBefore(query.receivedBefore())) return null;
        String sender = header(message, "From");
        if (sender.isBlank()) return null;
        String subject = header(message, "Subject");
        String threadId = message.path("threadId").asString(id);
        String snippet = message.path("snippet").asString("");
        return new GmailMessage(id, threadId, sender, subject, receivedAt, snippet);
    }

    private static String header(JsonNode message, String name) {
        JsonNode headers = message.path("payload").path("headers");
        if (!headers.isArray()) return "";
        for (JsonNode header : headers) {
            if (name.equalsIgnoreCase(header.path("name").asString("")))
                return header.path("value").asString("");
        }
        return "";
    }
}
