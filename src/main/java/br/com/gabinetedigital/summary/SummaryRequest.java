package br.com.gabinetedigital.summary;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

/** A local calendar day and the zone that defines its exact half-open instant range. */
public record SummaryRequest(LocalDate date, ZoneId timeZone) {
    public SummaryRequest {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(timeZone, "timeZone");
    }

    public Instant startsAt() {
        return date.atStartOfDay(timeZone).toInstant();
    }

    public Instant endsAt() {
        return date.plusDays(1).atStartOfDay(timeZone).toInstant();
    }
}
