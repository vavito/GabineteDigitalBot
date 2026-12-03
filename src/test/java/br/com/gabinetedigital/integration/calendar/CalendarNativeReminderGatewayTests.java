package br.com.gabinetedigital.integration.calendar;

import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import java.time.*;
import org.junit.jupiter.api.*;
import org.springframework.http.*;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class CalendarNativeReminderGatewayTests {
    static final String ID="abcd0123456789abcdef0123456789ab",ACTIVITY="3e10e736-8311-453a-b549-a25c735d3476";
    static final String URL="https://www.googleapis.com/calendar/v3/calendars/primary/events";
    ObjectMapper mapper=new ObjectMapper();MockRestServiceServer server;GoogleCalendarApiGateway gateway;
    @BeforeEach void setup() {
        var oauth=mock(GoogleOAuthService.class);when(oauth.accessToken()).thenReturn("fake_test_token");
        var builder=RestClient.builder();server=MockRestServiceServer.bindTo(builder).build();gateway=new GoogleCalendarApiGateway(oauth,builder);
    }
    String response(boolean notify,boolean allDay) {
        return "{\"id\":\""+ID+"\",\"summary\":\"Tinta\",\"start\":"+(allDay?"{\"date\":\"2027-01-15\"}":"{\"dateTime\":\"2027-01-15T15:00:00Z\"}")
            +",\"end\":"+(allDay?"{\"date\":\"2027-01-16\"}":"{\"dateTime\":\"2027-01-15T15:30:00Z\"}")
            +",\"reminders\":{\"useDefault\":false"+(notify?",\"overrides\":[{\"method\":\"popup\",\"minutes\":30}]":"")
            +"},\"extendedProperties\":{\"private\":{\"gabineteActivityId\":\""+ACTIVITY+"\"}}}";
    }
    CreateCalendarEventCommand command(boolean notify,boolean allDay) {
        return new CreateCalendarEventCommand(ID,"Tinta",null,allDay?null:Instant.parse("2027-01-15T15:00:00Z"),
            allDay?null:Instant.parse("2027-01-15T15:30:00Z"),allDay?LocalDate.of(2027,1,15):null,ZoneId.of("America/Sao_Paulo"),
            new CalendarEventOptions(notify,notify?30:null,true,ACTIVITY));
    }
    @Test void optOutExplicitlyDisablesDefaultsAndSendsEmptyNativeOverrides() {
        server.expect(requestTo(URL+"/"+ID)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST)).andExpect(req->{
            var json=mapper.readTree(((MockClientHttpRequest)req).getBodyAsString());
            assertThat(json.path("reminders").path("useDefault").asBoolean()).isFalse();
            assertThat(json.path("reminders").path("overrides").isArray()).isTrue();assertThat(json.path("reminders").path("overrides").size()).isZero();
            assertThat(json.path("transparency").asString()).isEqualTo("transparent");
            assertThat(json.path("attendees").isMissingNode()).isTrue();
        }).andRespond(withSuccess(response(false,true),MediaType.APPLICATION_JSON));
        var result=gateway.createEvent(command(false,true));assertThat(result.status()).isEqualTo(IntegrationStatus.AVAILABLE);
        assertThat(result.value().metadata().reminderMinutes()).isEmpty();server.verify();
    }
    @Test void pairedReminderSendsExactNativePopupMinutes() {
        server.expect(requestTo(URL+"/"+ID)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST)).andExpect(req->{
            var json=mapper.readTree(((MockClientHttpRequest)req).getBodyAsString());var reminder=json.path("reminders").path("overrides").get(0);
            assertThat(reminder.path("method").asString()).isEqualTo("popup");assertThat(reminder.path("minutes").asInt()).isEqualTo(30);
        }).andRespond(withSuccess(response(true,false),MediaType.APPLICATION_JSON));
        assertThat(gateway.createEvent(command(true,false)).status()).isEqualTo(IntegrationStatus.AVAILABLE);server.verify();
    }
    @Test void mismatchedNativeAlertOnExistingIdentityDoesNotCreateDuplicateOrOverwrite() {
        server.expect(requestTo(URL+"/"+ID)).andRespond(withSuccess(response(false,false),MediaType.APPLICATION_JSON));
        assertThat(gateway.createEvent(command(true,false)).status()).isEqualTo(IntegrationStatus.ERROR);server.verify();
    }
    @Test void reschedulePatchesOnlyTimesAndUsesVersionCheck() {
        var original=response(true,false).replace("{\"id\"", "{\"etag\":\"version1\",\"id\"");
        var updated=original.replace("15:00:00Z","16:00:00Z").replace("15:30:00Z","16:30:00Z");
        server.expect(requestTo(URL+"/"+ID)).andRespond(withSuccess(original,MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL+"/"+ID+"?sendUpdates=none")).andExpect(method(HttpMethod.PATCH))
            .andExpect(header("If-Match","version1")).andExpect(req->{
                var body=mapper.readTree(((MockClientHttpRequest)req).getBodyAsString());
                assertThat(body.size()).isEqualTo(2);
                assertThat(body.path("start").path("dateTime").asString()).isEqualTo("2027-01-15T16:00:00Z");
                assertThat(body.path("reminders").isMissingNode()).isTrue();
            }).andRespond(withSuccess(updated,MediaType.APPLICATION_JSON));
        assertThat(gateway.rescheduleEvent("primary",ID,ZoneId.of("America/Sao_Paulo"),
            Instant.parse("2027-01-15T16:00:00Z"),Instant.parse("2027-01-15T16:30:00Z")).status())
            .isEqualTo(IntegrationStatus.AVAILABLE);
        server.verify();
    }
    @Test void rescheduleRejectsGuestsWithoutPatching() {
        var original=response(true,false).replace("{\"id\"", "{\"etag\":\"version1\",\"attendees\":[{\"email\":\"guest@example.com\"}],\"id\"");
        server.expect(requestTo(URL+"/"+ID)).andRespond(withSuccess(original,MediaType.APPLICATION_JSON));
        assertThat(gateway.rescheduleEvent("primary",ID,ZoneId.of("America/Sao_Paulo"),
            Instant.parse("2027-01-15T16:00:00Z"),Instant.parse("2027-01-15T16:30:00Z")).status())
            .isEqualTo(IntegrationStatus.ERROR);
        server.verify();
    }
    @Test void rescheduleReportsConflictInsteadOfClaimingSuccess() {
        var original=response(true,false).replace("{\"id\"", "{\"etag\":\"version1\",\"id\"");
        server.expect(requestTo(URL+"/"+ID)).andRespond(withSuccess(original,MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL+"/"+ID+"?sendUpdates=none")).andRespond(withStatus(HttpStatus.PRECONDITION_FAILED));
        var result=gateway.rescheduleEvent("primary",ID,ZoneId.of("America/Sao_Paulo"),
            Instant.parse("2027-01-15T16:00:00Z"),Instant.parse("2027-01-15T16:30:00Z"));
        assertThat(result.status()).isEqualTo(IntegrationStatus.ERROR);
        assertThat(result.message()).contains("alterado enquanto");
        server.verify();
    }
    @Test void removedEventIsDistinguishedFromTemporaryFailure() {
        server.expect(requestTo(URL+"/"+ID)).andRespond(withStatus(HttpStatus.GONE));
        var result=gateway.getEvent("primary",ID,ZoneId.of("America/Sao_Paulo"));
        assertThat(result.status()).isEqualTo(IntegrationStatus.AVAILABLE);assertThat(result.value()).isEmpty();server.verify();
    }
}
