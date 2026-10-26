package br.com.gabinetedigital.integration.calendar;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** A validated event proposal. The id is assigned by the backend for retry-safe insertion. */
public record CreateCalendarEventCommand(
    String eventId,
    String title,
    String description,
    Instant startsAt,
    Instant endsAt,
    LocalDate allDayDate,
    ZoneId timeZone,
    CalendarEventOptions options
) {
    public CreateCalendarEventCommand(String eventId,String title,String description,Instant startsAt,Instant endsAt,
                                     LocalDate allDayDate,ZoneId timeZone) {
        this(eventId,title,description,startsAt,endsAt,allDayDate,timeZone,null);
    }
    public CreateCalendarEventCommand {
        if (eventId == null || !eventId.matches("[a-v0-9]{16,64}"))
            throw new IllegalArgumentException("Identificador externo de evento inválido.");
        if (title == null || title.isBlank() || title.length() > 200)
            throw new IllegalArgumentException("Título do evento inválido.");
        if (description != null && description.length() > 1000)
            throw new IllegalArgumentException("Descrição do evento excede o limite.");
        if (timeZone == null) throw new IllegalArgumentException("Fuso horário obrigatório.");
        boolean timed = startsAt != null || endsAt != null;
        boolean allDay = allDayDate != null;
        if (timed == allDay) throw new IllegalArgumentException("Informe um horário ou uma data de dia inteiro.");
        if (timed && (startsAt == null || endsAt == null || !endsAt.isAfter(startsAt)))
            throw new IllegalArgumentException("Horário final precisa ser posterior ao inicial.");
    }
}
