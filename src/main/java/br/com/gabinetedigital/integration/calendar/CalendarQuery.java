package br.com.gabinetedigital.integration.calendar;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

/** Janela semiaberta; IDs vazios usam o calendário padrão autorizado. */
public record CalendarQuery(Instant startsAtInclusive, Instant endsAtExclusive, ZoneId timeZone,
                            List<String> calendarIds) {
    public CalendarQuery {
        Objects.requireNonNull(startsAtInclusive, "startsAtInclusive");
        Objects.requireNonNull(endsAtExclusive, "endsAtExclusive");
        Objects.requireNonNull(timeZone, "timeZone");
        if (!endsAtExclusive.isAfter(startsAtInclusive))
            throw new IllegalArgumentException("O fim da consulta precisa ser posterior ao início.");
        calendarIds = List.copyOf(calendarIds == null ? List.of() : calendarIds);
        if (calendarIds.stream().anyMatch(id -> id == null || id.isBlank()))
            throw new IllegalArgumentException("IDs de calendário não podem ser vazios.");
    }
}
