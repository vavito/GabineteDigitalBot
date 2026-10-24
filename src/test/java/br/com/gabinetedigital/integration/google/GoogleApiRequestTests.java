package br.com.gabinetedigital.integration.google;

import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.calendar.CalendarQuery;
import br.com.gabinetedigital.integration.calendar.GoogleCalendarApiGateway;
import br.com.gabinetedigital.integration.gmail.GmailQuery;
import br.com.gabinetedigital.integration.gmail.GoogleGmailApiGateway;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GoogleApiRequestTests {
    private static final Instant START = Instant.parse("2026-10-24T03:00:00Z");
    private static final Instant END = Instant.parse("2026-10-25T03:00:00Z");
    private final GoogleOAuthService oauth = mock(GoogleOAuthService.class);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    GoogleApiRequestTests() {
        when(oauth.accessToken()).thenReturn("test-access");
    }

    @Test
    void calendarUsesAbsoluteUrlsAndPreservesPaginationToken() {
        server.expect(request -> {
            assertThat(request.getURI().getScheme()).isEqualTo("https");
            assertThat(request.getURI().getHost()).isEqualTo("www.googleapis.com");
            assertThat(request.getURI().getPath()).isEqualTo("/calendar/v3/calendars/client+tag@example.com/events");
        }).andExpect(header("Authorization", "Bearer test-access"))
            .andRespond(withSuccess("""
                {"items":[{"id":"event1","summary":"Reunião",
                 "start":{"dateTime":"2026-10-24T12:00:00-03:00"},
                 "end":{"dateTime":"2026-10-24T13:00:00-03:00"}}],"nextPageToken":"next+page/="}
                """, MediaType.APPLICATION_JSON));
        server.expect(request -> assertThat(URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8))
                .contains("pageToken=next+page/="))
            .andRespond(withSuccess("""
                {"items":[{"id":"event2","summary":"Dia inteiro",
                 "start":{"date":"2026-10-24"},"end":{"date":"2026-10-25"}}]}
                """, MediaType.APPLICATION_JSON));

        var result = new GoogleCalendarApiGateway(oauth, builder).listEvents(
            new CalendarQuery(START, END, ZoneId.of("America/Sao_Paulo"), List.of("client+tag@example.com")));

        assertThat(result.status()).isEqualTo(IntegrationStatus.AVAILABLE);
        assertThat(result.value()).hasSize(2);
        assertThat(result.value().getFirst().allDay()).isTrue();
        server.verify();
    }

    @Test
    void gmailEncodesSearchOnceAndRetrievesMetadataUsingAbsoluteUrl() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("gmail.googleapis.com");
            assertThat(request.getURI().getPath()).isEqualTo("/gmail/v1/users/me/messages");
            assertThat(URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8))
                .contains("q=in:inbox after:").contains(" -category:promotions");
            assertThat(request.getURI().getRawQuery()).doesNotContain("%2520");
        }).andRespond(withSuccess("{\"messages\":[{\"id\":\"message1\"}]}", MediaType.APPLICATION_JSON));
        server.expect(request -> {
            assertThat(request.getURI().getScheme()).isEqualTo("https");
            assertThat(request.getURI().getHost()).isEqualTo("gmail.googleapis.com");
            assertThat(request.getURI().getPath()).isEqualTo("/gmail/v1/users/me/messages/message1");
            assertThat(URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8))
                .contains("format=full").contains("fields=id,threadId,internalDate,snippet,payload(headers(name,value))");
        }).andRespond(withSuccess("""
            {"id":"message1","threadId":"thread1","internalDate":"%s","snippet":"Trecho de teste",
             "payload":{"headers":[{"name":"From","value":"sender@example.com"},
                                    {"name":"Subject","value":"Assunto de teste"}]}}
            """.formatted(START.plusSeconds(3600).toEpochMilli()), MediaType.APPLICATION_JSON));

        var result = new GoogleGmailApiGateway(oauth, builder).listRecentMessages(new GmailQuery(START, END, 20));

        assertThat(result.status()).isEqualTo(IntegrationStatus.AVAILABLE);
        assertThat(result.value()).hasSize(1);
        assertThat(result.value().getFirst().subject()).isEqualTo("Assunto de teste");
        server.verify();
    }

    @Test
    void gmailDistinguishesSuccessfulEmptySearch() {
        server.expect(anything()).andRespond(withSuccess("{\"resultSizeEstimate\":0}", MediaType.APPLICATION_JSON));
        var result = new GoogleGmailApiGateway(oauth, builder).listRecentMessages(new GmailQuery(START, END, 20));
        assertThat(result.status()).isEqualTo(IntegrationStatus.AVAILABLE);
        assertThat(result.value()).isEmpty();
        server.verify();
    }
}
