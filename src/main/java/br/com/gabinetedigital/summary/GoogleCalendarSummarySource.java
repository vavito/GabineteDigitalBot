package br.com.gabinetedigital.summary;

import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.calendar.CalendarEvent;
import br.com.gabinetedigital.integration.calendar.CalendarGateway;
import br.com.gabinetedigital.integration.calendar.CalendarQuery;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class GoogleCalendarSummarySource implements SummarySource {
    private final CalendarGateway calendar;

    public GoogleCalendarSummarySource(CalendarGateway calendar) {
        this.calendar = calendar;
    }

    @Override
    public SummarySourceId sourceId() {
        return SummarySourceId.GOOGLE_CALENDAR;
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        var result = calendar.listEvents(new CalendarQuery(request.startsAt(), request.endsAt(), request.timeZone(), List.of()));
        if (result.status() == IntegrationStatus.DISCONNECTED)
            return SummarySourceResult.disconnected(sourceId(), result.message());
        if (result.status() == IntegrationStatus.ERROR)
            return SummarySourceResult.error(sourceId(), result.message());
        List<SummaryItem> items = result.value().stream().map(event -> toItem(event, request)).toList();
        return SummarySourceResult.available(sourceId(), items, result.message(), result.simulated());
    }

    private static SummaryItem toItem(CalendarEvent event, SummaryRequest request) {
        Instant startsAt = event.allDay()
            ? event.allDayStartsOn().atStartOfDay(request.timeZone()).toInstant()
            : event.startsAt();
        String detail = event.allDay()
            ? "Dia inteiro: " + event.allDayStartsOn() + " (fim exclusivo " + event.allDayEndsOnExclusive() + ")"
            : event.startsAt().atZone(request.timeZone()).toLocalTime() + "–"
                + event.endsAt().atZone(request.timeZone()).toLocalTime();
        return new SummaryItem("calendar:" + event.calendarId() + ":" + event.id(), event.title(), detail, startsAt);
    }
}
