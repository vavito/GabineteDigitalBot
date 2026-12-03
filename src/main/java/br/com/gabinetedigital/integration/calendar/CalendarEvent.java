package br.com.gabinetedigital.integration.calendar;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/** Evento normalizado. Eventos de horário usam instantes; eventos de dia inteiro usam datas. */
public record CalendarEvent(
    String id,
    String calendarId,
    String title,
    Instant startsAt,
    Instant endsAt,
    LocalDate allDayStartsOn,
    LocalDate allDayEndsOnExclusive,
    CalendarEventMetadata metadata,
    String description,
    String htmlLink
) {
    public CalendarEvent(String id,String calendarId,String title,Instant startsAt,Instant endsAt,
                         LocalDate allDayStartsOn,LocalDate allDayEndsOnExclusive) {
        this(id,calendarId,title,startsAt,endsAt,allDayStartsOn,allDayEndsOnExclusive,null);
    }
    public CalendarEvent(String id, String calendarId, String title, Instant startsAt, Instant endsAt,
                         LocalDate allDayStartsOn, LocalDate allDayEndsOnExclusive, CalendarEventMetadata metadata) {
        this(id, calendarId, title, startsAt, endsAt, allDayStartsOn, allDayEndsOnExclusive, metadata, null, null);
    }

    public CalendarEvent {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("ID externo do evento obrigatório.");
        if (calendarId == null || calendarId.isBlank()) throw new IllegalArgumentException("ID do calendário obrigatório.");
        if (title == null || title.isBlank()) throw new IllegalArgumentException("Título do evento obrigatório.");
        boolean timed = startsAt != null || endsAt != null;
        boolean allDay = allDayStartsOn != null || allDayEndsOnExclusive != null;
        if (timed == allDay) throw new IllegalArgumentException("Informe horário ou datas de dia inteiro, não ambos.");
        if (timed) {
            Objects.requireNonNull(startsAt, "startsAt");
            Objects.requireNonNull(endsAt, "endsAt");
            if (endsAt.isBefore(startsAt)) throw new IllegalArgumentException("Fim do evento anterior ao início.");
        } else {
            Objects.requireNonNull(allDayStartsOn, "allDayStartsOn");
            Objects.requireNonNull(allDayEndsOnExclusive, "allDayEndsOnExclusive");
            if (!allDayEndsOnExclusive.isAfter(allDayStartsOn))
                throw new IllegalArgumentException("Fim do evento de dia inteiro inválido.");
        }
    }

    public boolean allDay() {
        return allDayStartsOn != null;
    }
}
