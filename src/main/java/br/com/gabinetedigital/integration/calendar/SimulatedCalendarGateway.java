package br.com.gabinetedigital.integration.calendar;

import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.IntegrationStatus;
import java.util.List;
import java.util.Objects;

/** Adaptador fictício para desenvolvimento e avaliações; não é um bean da aplicação. */
public final class SimulatedCalendarGateway implements CalendarGateway {
    private final List<CalendarEvent> events;
    private final IntegrationStatus forcedStatus;

    public SimulatedCalendarGateway(List<CalendarEvent> events) {
        this.events = List.copyOf(Objects.requireNonNull(events, "events"));
        this.forcedStatus = IntegrationStatus.AVAILABLE;
    }

    private SimulatedCalendarGateway(IntegrationStatus forcedStatus) {
        this.events = List.of();
        this.forcedStatus = forcedStatus;
    }

    public static SimulatedCalendarGateway disconnected() {
        return new SimulatedCalendarGateway(IntegrationStatus.DISCONNECTED);
    }

    public static SimulatedCalendarGateway failing() {
        return new SimulatedCalendarGateway(IntegrationStatus.ERROR);
    }

    @Override
    public IntegrationResult<List<CalendarEvent>> listEvents(CalendarQuery query) {
        Objects.requireNonNull(query, "query");
        if (forcedStatus == IntegrationStatus.DISCONNECTED)
            return IntegrationResult.disconnected("Simulação: Google Agenda desconectado.", true);
        if (forcedStatus == IntegrationStatus.ERROR)
            return IntegrationResult.error("Simulação: falha ao consultar Google Agenda.", true);
        List<CalendarEvent> matching = events.stream().filter(event ->
            query.calendarIds().isEmpty() || query.calendarIds().contains(event.calendarId()))
            .filter(event -> event.allDay()
                ? event.allDayEndsOnExclusive().isAfter(query.startsAtInclusive().atZone(query.timeZone()).toLocalDate())
                    && event.allDayStartsOn().atStartOfDay(query.timeZone()).toInstant().isBefore(query.endsAtExclusive())
                : event.endsAt().isAfter(query.startsAtInclusive()) && event.startsAt().isBefore(query.endsAtExclusive()))
            .toList();
        return IntegrationResult.available(matching, "Dados fictícios de calendário; não correspondem à conta Google.", true);
    }
}
