package br.com.gabinetedigital.integration.calendar;

import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.google.GoogleAuthorizationRequiredException;
import br.com.gabinetedigital.integration.google.GoogleIntegrationException;
import br.com.gabinetedigital.integration.google.GoogleOAuthNotConfiguredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

/** Authorized Calendar queries, private activities and legacy approved events. */
@Component
public class GoogleCalendarApiGateway implements CalendarGateway {
    private static final String CALENDAR_API = "https://www.googleapis.com/calendar/v3/calendars";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_EVENTS_PER_CALENDAR = 500;
    private final GoogleOAuthService oauth;
    private final RestClient restClient;

    public GoogleCalendarApiGateway(GoogleOAuthService oauth, RestClient.Builder builder) {
        this.oauth = oauth;
        this.restClient = builder.build();
    }

    @Override
    public IntegrationResult<List<CalendarEvent>> listEvents(CalendarQuery query) {
        if (query == null) return IntegrationResult.error("Consulta de calendário inválida.");
        if (query.calendarIds().size() > 5)
            return IntegrationResult.error("A consulta pode abranger no máximo cinco calendários.");
        try {
            String accessToken = oauth.accessToken();
            List<String> calendarIds = query.calendarIds().isEmpty() ? List.of("primary") : query.calendarIds();
            List<CalendarEvent> events = new ArrayList<>();
            for (String calendarId : calendarIds) events.addAll(readCalendar(calendarId, query, accessToken));
            events.sort(Comparator.comparing(event -> event.allDay()
                ? event.allDayStartsOn().atStartOfDay(query.timeZone()).toInstant() : event.startsAt()));
            return IntegrationResult.available(List.copyOf(events), "Eventos consultados no Google Agenda.", false);
        } catch (GoogleOAuthNotConfiguredException | GoogleAuthorizationRequiredException disconnected) {
            return IntegrationResult.disconnected("Conecte novamente a conta Google para consultar a Agenda.");
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 401) {
                oauth.markAuthorizationRequired();
                return IntegrationResult.disconnected("A autorização Google expirou; conecte novamente a conta.");
            }
            return IntegrationResult.error("Falha ao consultar eventos do Google Agenda.");
        } catch (RuntimeException failure) {
            return IntegrationResult.error("Falha ao consultar eventos do Google Agenda.");
        }
    }

    @Override
    public IntegrationResult<CalendarEvent> createEvent(CreateCalendarEventCommand command) {
        if (command == null) return IntegrationResult.error("Evento inválido.");
        try {
            String accessToken = oauth.accessToken();
            JsonNode existing = findById(command.eventId(), accessToken);
            if (existing != null) {
                CalendarEvent event = toEvent(existing, "primary", command.timeZone());
                if (sameEvent(event, command))
                    return IntegrationResult.available(event, "O evento já estava criado no Google Agenda.", false);
                return IntegrationResult.error("O identificador idempotente já pertence a outro evento.");
            }
            Map<String, Object> body = eventBody(command);
            JsonNode created = restClient.post().uri(CALENDAR_API + "/primary/events")
                .headers(headers -> headers.setBearerAuth(accessToken)).body(body)
                .retrieve().body(JsonNode.class);
            if (created == null) return IntegrationResult.error("O Google Agenda não confirmou a criação do evento.");
            var event=toEvent(created,"primary",command.timeZone());
            if(event==null || !sameEvent(event,command)) return IntegrationResult.error("A Agenda não confirmou o evento e seus avisos.");
            return IntegrationResult.available(event,"Evento criado no Google Agenda.",false);
        } catch (GoogleOAuthNotConfiguredException | GoogleAuthorizationRequiredException disconnected) {
            return IntegrationResult.disconnected("Conecte novamente a conta Google para criar eventos.");
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 401) {
                oauth.markAuthorizationRequired();
                return IntegrationResult.disconnected("A autorização Google expirou; conecte novamente a conta.");
            }
            if (failure.getStatusCode().value() == 409) {
                try {
                    JsonNode existing = findById(command.eventId(), oauth.accessToken());
                    if (existing != null) {
                        CalendarEvent event = toEvent(existing, "primary", command.timeZone());
                        if (sameEvent(event, command))
                            return IntegrationResult.available(event, "O evento já estava criado no Google Agenda.", false);
                    }
                } catch (RuntimeException ignored) {
                    // Preserve a generic result; do not expose remote error bodies to the user.
                }
            }
            return IntegrationResult.error("Falha ao criar evento no Google Agenda.");
        } catch (RuntimeException failure) {
            return IntegrationResult.error("Falha ao criar evento no Google Agenda.");
        }
    }

    @Override
    public IntegrationResult<java.util.Optional<CalendarEvent>> getEvent(String calendarId,String eventId,java.time.ZoneId zone) {
        try {
            var item=restClient.get().uri(CALENDAR_API+"/{calendarId}/events/{eventId}",calendarId,eventId)
                .headers(h->h.setBearerAuth(oauth.accessToken())).retrieve().body(JsonNode.class);
            if(item==null) return IntegrationResult.error("A Agenda não confirmou a consulta.");
            if("cancelled".equals(item.path("status").asString()))
                return IntegrationResult.available(java.util.Optional.empty(),"Evento cancelado.",false);
            var event=toEvent(item,calendarId,zone);
            return event==null ? IntegrationResult.error("Evento sem dados de horário válidos.")
                : IntegrationResult.available(java.util.Optional.of(event),"Evento consultado.",false);
        } catch(GoogleOAuthNotConfiguredException | GoogleAuthorizationRequiredException ex) {
            return IntegrationResult.disconnected("A conta Google precisa ser reconectada.");
        } catch(RestClientResponseException ex) {
            if(ex.getStatusCode().value()==404 || ex.getStatusCode().value()==410)
                return IntegrationResult.available(java.util.Optional.empty(),"Evento removido.",false);
            if(ex.getStatusCode().value()==401) oauth.markAuthorizationRequired();
            return IntegrationResult.error("Não consegui conferir o evento na Agenda.");
        } catch(RuntimeException ex) { return IntegrationResult.error("Não consegui conferir o evento na Agenda."); }
    }

    @Override
    public IntegrationResult<CalendarEvent> configureEvent(String calendarId,String eventId,java.time.ZoneId zone,CalendarEventOptions options) {
        try {
            var body=new LinkedHashMap<String,Object>(); putOptions(body,options);
            var item=restClient.patch().uri(CALENDAR_API+"/{calendarId}/events/{eventId}",calendarId,eventId)
                .headers(h->h.setBearerAuth(oauth.accessToken())).body(body).retrieve().body(JsonNode.class);
            var event=item==null ? null : toEvent(item,calendarId,zone);
            return event!=null && sameOptions(event,options)
                ? IntegrationResult.available(event,"Avisos configurados na Agenda.",false)
                : IntegrationResult.error("A Agenda não confirmou os avisos solicitados.");
        } catch(GoogleOAuthNotConfiguredException | GoogleAuthorizationRequiredException ex) {
            return IntegrationResult.disconnected("A conta Google precisa ser reconectada.");
        } catch(RuntimeException ex) { return IntegrationResult.error("Não consegui configurar os avisos na Agenda."); }
    }

    @Override
    public IntegrationResult<CalendarEvent> rescheduleEvent(String calendarId, String eventId, java.time.ZoneId zone,
            Instant startsAt, Instant endsAt) {
        if (startsAt == null || endsAt == null || !endsAt.isAfter(startsAt))
            return IntegrationResult.error("Informe início e fim válidos para a atividade.");
        try {
            String token = oauth.accessToken();
            var original = restClient.get().uri(CALENDAR_API+"/{calendarId}/events/{eventId}",calendarId,eventId)
                .headers(h->h.setBearerAuth(token)).retrieve().body(JsonNode.class);
            if (original == null || "cancelled".equals(original.path("status").asString()))
                return IntegrationResult.error("O evento não está mais disponível.");
            if (original.path("attendees").size() > 0 || original.path("recurrence").size() > 0
                || !original.path("recurringEventId").isMissingNode())
                return IntegrationResult.error("Altere eventos com convidados ou recorrência diretamente no Google Agenda.");
            var etag = original.path("etag").asString("");
            if (etag.isBlank()) return IntegrationResult.error("Não consegui verificar a versão do evento; tente novamente.");
            var current = toEvent(original, calendarId, zone);
            if (current == null || current.allDay())
                return IntegrationResult.error("Escolha uma atividade com horário definido.");
            if (startsAt.equals(current.startsAt()) && endsAt.equals(current.endsAt()))
                return IntegrationResult.available(current,"A atividade já está nesse horário.",false);
            var body = Map.of("start", Map.of("dateTime", startsAt.toString(), "timeZone", zone.getId()),
                "end", Map.of("dateTime", endsAt.toString(), "timeZone", zone.getId()));
            var item = restClient.patch().uri(CALENDAR_API+"/{calendarId}/events/{eventId}?sendUpdates=none",calendarId,eventId)
                .headers(h->{h.setBearerAuth(token);h.set("If-Match",etag);}).body(body).retrieve().body(JsonNode.class);
            var updated = item == null ? null : toEvent(item,calendarId,zone);
            return updated != null && startsAt.equals(updated.startsAt()) && endsAt.equals(updated.endsAt())
                ? IntegrationResult.available(updated,"Horário atualizado na Agenda.",false)
                : IntegrationResult.error("Não consegui confirmar o novo horário; confira a Agenda antes de tentar novamente.");
        } catch (GoogleOAuthNotConfiguredException | GoogleAuthorizationRequiredException ex) {
            return IntegrationResult.disconnected("A conta Google precisa ser reconectada.");
        } catch (RestClientResponseException ex) {
            return IntegrationResult.error(ex.getStatusCode().value() == 412
                ? "O evento foi alterado enquanto eu atualizava. Consulte a atividade e tente novamente."
                : "Não confirmei a alteração de horário; confira a Agenda antes de tentar novamente.");
        } catch (RuntimeException ex) {
            return IntegrationResult.error("Não confirmei a alteração de horário; confira a Agenda antes de tentar novamente.");
        }
    }

    private List<CalendarEvent> readCalendar(String calendarId, CalendarQuery query, String accessToken) {
        List<CalendarEvent> events = new ArrayList<>();
        String pageToken = null;
        do {
            var builder = UriComponentsBuilder.fromUriString(CALENDAR_API + "/{calendarId}/events")
                .queryParam("timeMin", query.startsAtInclusive().toString())
                .queryParam("timeMax", query.endsAtExclusive().toString())
                .queryParam("singleEvents", "true")
                .queryParam("orderBy", "startTime")
                .queryParam("maxResults", PAGE_SIZE);
            if (pageToken != null) builder.queryParam("pageToken", "{pageToken}");
            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("calendarId", calendarId);
            if (pageToken != null) variables.put("pageToken", pageToken);
            JsonNode response = restClient.get().uri(builder.encode().buildAndExpand(variables).toUri())
                .headers(headers -> headers.setBearerAuth(accessToken))
                .retrieve().body(JsonNode.class);
            if (response == null || !response.path("items").isArray()) break;
            for (JsonNode item : response.path("items")) {
                if ("cancelled".equals(item.path("status").asString(""))) continue;
                CalendarEvent event = toEvent(item, calendarId, query.timeZone());
                if (event != null) events.add(event);
                if (events.size() >= MAX_EVENTS_PER_CALENDAR) break;
            }
            pageToken = response.path("nextPageToken").asString(null);
        } while (pageToken != null && events.size() < MAX_EVENTS_PER_CALENDAR);
        return events;
    }

    private static Instant parseInstant(String value, String timeZone, CalendarQuery query) {
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (java.time.format.DateTimeParseException noOffset) {
            var zone = timeZone == null || timeZone.isBlank() ? query.timeZone() : java.time.ZoneId.of(timeZone);
            return LocalDateTime.parse(value).atZone(zone).toInstant();
        }
    }

    private JsonNode findById(String eventId, String accessToken) {
        try {
            return restClient.get().uri(CALENDAR_API + "/primary/events/{eventId}", eventId)
                .headers(headers -> headers.setBearerAuth(accessToken)).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 404) return null;
            throw failure;
        }
    }

    private static Map<String, Object> eventBody(CreateCalendarEventCommand command) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", command.eventId());
        body.put("summary", command.title());
        if (command.description() != null && !command.description().isBlank())
            body.put("description", command.description());
        if (command.allDayDate() != null) {
            body.put("start", Map.of("date", command.allDayDate().toString()));
            body.put("end", Map.of("date", command.allDayDate().plusDays(1).toString()));
        } else {
            body.put("start", Map.of("dateTime", command.startsAt().toString(), "timeZone", command.timeZone().getId()));
            body.put("end", Map.of("dateTime", command.endsAt().toString(), "timeZone", command.timeZone().getId()));
        }
        if(command.options()!=null) putOptions(body,command.options());
        return body;
    }

    private static void putOptions(Map<String,Object> body,CalendarEventOptions options) {
        body.put("reminders",Map.of("useDefault",false,"overrides",options.notifyEnabled()
            ? List.of(Map.of("method","popup","minutes",options.minutesBefore())) : List.of()));
        body.put("transparency",options.transparent() ? "transparent" : "opaque");
        body.put("visibility","private");
        if(options.activityId()!=null) body.put("extendedProperties",Map.of("private",Map.of("gabineteActivityId",options.activityId())));
    }

    private static boolean sameOptions(CalendarEvent event,CalendarEventOptions options) {
        if(options==null) return true;
        var meta=event.metadata();
        if(meta==null || meta.useDefaultReminders()) return false;
        return meta.reminderMinutes().equals(options.notifyEnabled() ? List.of(options.minutesBefore()) : List.of())
            && (options.activityId()==null || options.activityId().equals(meta.activityId()));
    }

    private static boolean sameEvent(CalendarEvent event, CreateCalendarEventCommand command) {
        if(event==null || !sameOptions(event,command.options())) return false;
        if (!event.title().equals(command.title()) || event.allDay() != (command.allDayDate() != null)) return false;
        if (command.allDayDate() != null)
            return event.allDayStartsOn().equals(command.allDayDate())
                && event.allDayEndsOnExclusive().equals(command.allDayDate().plusDays(1));
        return event.startsAt().equals(command.startsAt()) && event.endsAt().equals(command.endsAt());
    }

    private static CalendarEvent toEvent(JsonNode item, String calendarId, java.time.ZoneId timeZone) {
        String id = item.path("id").asString("");
        if (id.isBlank() || "cancelled".equals(item.path("status").asString())) return null;
        CalendarEventMetadata metadata=null;
        if(item.path("reminders").isObject()) {
            var minutes=new ArrayList<Integer>();
            for(var reminder:item.path("reminders").path("overrides"))
                if(reminder.path("minutes").isIntegralNumber()) minutes.add(reminder.path("minutes").asInt());
            metadata=new CalendarEventMetadata(item.path("reminders").path("useDefault").asBoolean(false),minutes,
                item.path("extendedProperties").path("private").path("gabineteActivityId").asString(null));
        }
        String title = item.path("summary").asString("(sem título)");
        JsonNode start = item.path("start");
        JsonNode end = item.path("end");
        if (start.hasNonNull("date") && end.hasNonNull("date")) {
            LocalDate startDate = LocalDate.parse(start.path("date").asString());
            LocalDate endDate = LocalDate.parse(end.path("date").asString());
            return new CalendarEvent(id, calendarId, title, null, null, startDate, endDate, metadata,
                item.path("description").asString(null), item.path("htmlLink").asString(null));
        }
        if (start.hasNonNull("dateTime") && end.hasNonNull("dateTime")) {
            Instant startsAt = parseInstant(start.path("dateTime").asString(), start.path("timeZone").asString(""), timeZone);
            Instant endsAt = parseInstant(end.path("dateTime").asString(), end.path("timeZone").asString(""), timeZone);
            return new CalendarEvent(id, calendarId, title, startsAt, endsAt, null, null, metadata,
                item.path("description").asString(null), item.path("htmlLink").asString(null));
        }
        return null;
    }

    private static Instant parseInstant(String value, String timeZone, java.time.ZoneId fallbackZone) {
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (java.time.format.DateTimeParseException noOffset) {
            var zone = timeZone == null || timeZone.isBlank() ? fallbackZone : java.time.ZoneId.of(timeZone);
            return LocalDateTime.parse(value).atZone(zone).toInstant();
        }
    }
}
