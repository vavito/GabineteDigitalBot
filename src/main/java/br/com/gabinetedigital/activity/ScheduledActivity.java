package br.com.gabinetedigital.activity;

import java.time.*;
import java.util.UUID;

public record ScheduledActivity(UUID id,UUID sourceRequestId,String title,String description,String kind,
        Instant startsAt,Instant endsAt,LocalDate date,String timeZone,boolean notifyEnabled,Integer minutesBefore,
        String calendarId,String calendarEventId,String status,String origin,String originId,int syncAttempts,
        Instant lastSyncAt,String lastError) {
    public Instant noticeAt() { return notifyEnabled ? (startsAt!=null ? startsAt : date.atStartOfDay(ZoneId.of(timeZone)).toInstant()).minusSeconds(minutesBefore*60L) : null; }
}
