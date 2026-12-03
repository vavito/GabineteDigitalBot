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

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public GoogleCalendarSummarySource(CalendarGateway calendar) {
        this(calendar, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public GoogleCalendarSummarySource(CalendarGateway calendar, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.calendar = calendar;
        this.jdbc = jdbc;
    }

    @Override
    public SummarySourceId sourceId() {
        return SummarySourceId.GOOGLE_CALENDAR;
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        var result = calendar.listEvents(new CalendarQuery(request.startsAt(), request.endsAt(), request.timeZone(), List.of()));
        if (result.status() != IntegrationStatus.AVAILABLE && jdbc != null) {
            var local = jdbc.query("""
                select id, title, starts_at from scheduled_activities
                where status = 'ACTIVE' and (scheduled_date = ? or (starts_at < ? and ends_at > ?))
                order by starts_at nulls first, id
                """, (rs, row) -> {
                    var starts = rs.getTimestamp("starts_at");
                    return new SummaryItem("local:" + rs.getObject("id"), rs.getString("title"),
                        starts == null ? "Dia inteiro" : java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                            .withZone(request.timeZone()).format(starts.toInstant()), null);
                }, java.sql.Date.valueOf(request.date()), java.sql.Timestamp.from(request.endsAt()),
                    java.sql.Timestamp.from(request.startsAt()));
            if (!local.isEmpty()) return SummarySourceResult.available(sourceId(), local,
                "Agenda indisponível. Exibindo os registros salvos no bot.", false);
        }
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
            ? "Dia inteiro"
            : java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(request.timeZone()).format(event.startsAt())
                + "–" + java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(request.timeZone()).format(event.endsAt());
        return new SummaryItem("calendar:" + event.calendarId() + ":" + event.id(), event.title(), detail, startsAt,
            event.description() == null || event.description().isBlank() ? null : event.htmlLink());
    }
}
