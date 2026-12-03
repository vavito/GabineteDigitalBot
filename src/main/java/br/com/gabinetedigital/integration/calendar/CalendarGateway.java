package br.com.gabinetedigital.integration.calendar;

import br.com.gabinetedigital.integration.IntegrationResult;
import java.util.List;

/** Calendar queries, private activity creation and controlled native-alert configuration. */
public interface CalendarGateway {
    default IntegrationResult<CalendarEvent> rescheduleEvent(String calendarId, String eventId, java.time.ZoneId zone,
            java.time.Instant startsAt, java.time.Instant endsAt) {
        return IntegrationResult.error("Alteração de horário da Agenda indisponível.");
    }
    IntegrationResult<List<CalendarEvent>> listEvents(CalendarQuery query);

    default IntegrationResult<java.util.Optional<CalendarEvent>> getEvent(String calendarId,String eventId,java.time.ZoneId zone) {
        return IntegrationResult.error("Consulta individual da Agenda indisponível.");
    }

    default IntegrationResult<CalendarEvent> configureEvent(String calendarId,String eventId,java.time.ZoneId zone,CalendarEventOptions options) {
        return IntegrationResult.error("Configuração de avisos da Agenda indisponível.");
    }

    default IntegrationResult<CalendarEvent> createEvent(CreateCalendarEventCommand command) {
        return IntegrationResult.error("Criação de eventos não está disponível neste adaptador.");
    }
}
