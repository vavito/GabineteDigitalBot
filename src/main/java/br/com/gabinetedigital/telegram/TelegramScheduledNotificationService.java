package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.calendar.CalendarEvent;
import br.com.gabinetedigital.integration.calendar.CalendarGateway;
import br.com.gabinetedigital.integration.calendar.CalendarQuery;
import br.com.gabinetedigital.summary.SummarySnapshot;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Atomically binds each due source to one immutable recipient and one durable delivery (or a skip receipt). */
@Service
public class TelegramScheduledNotificationService {
    private final JdbcTemplate jdbc;
    private final DeliveryService deliveries;
    private final TelegramProperties telegram;
    private final ObjectMapper mapper;
    private final TelegramSummaryFormatter formatter;
    private final CalendarGateway calendar;
    private final ZoneId timeZone;
    private final Duration reminderWindow;
    private final Duration summaryWindow;
    private final Duration calendarReminderWindow;

    public TelegramScheduledNotificationService(JdbcTemplate jdbc, DeliveryService deliveries,
            TelegramProperties telegram, ObjectMapper mapper, TelegramSummaryFormatter formatter,
            CalendarGateway calendar,
            @Value("${app.telegram.reminder-max-lateness:PT1H}") Duration reminderWindow,
            @Value("${app.telegram.summary-max-lateness:PT6H}") Duration summaryWindow,
            @Value("${app.telegram.calendar-reminder-max-lateness:PT3M}") Duration calendarReminderWindow,
            @Value("${app.reminders.time-zone:America/Sao_Paulo}") String timeZone) {
        this.jdbc = jdbc;
        this.deliveries = deliveries;
        this.telegram = telegram;
        this.mapper = mapper;
        this.formatter = formatter;
        this.calendar = calendar;
        this.timeZone = ZoneId.of(timeZone);
        this.reminderWindow = validWindow(reminderWindow);
        this.summaryWindow = validWindow(summaryWindow);
        this.calendarReminderWindow = validWindow(calendarReminderWindow);
    }

    @Transactional
    public int enqueueDue(Instant now) {
        if (!telegram.enabled()) return 0;
        String recipient = Long.toString(telegram.requiredAllowedUserId());
        if (telegram.requiredAllowedUserId() <= 0) throw new IllegalStateException("Usuario Telegram invalido.");
        var reminders = jdbc.query("""
            select r.id, r.description, r.due_at, r.time_zone from reminders r
            where r.status = 'SCHEDULED' and r.due_at <= ?
                and not exists (select 1 from telegram_scheduled_notifications n
                    where n.source_type = 'REMINDER' and n.source_id = r.id)
            order by r.due_at, r.id limit 20 for update skip locked
            """, (rs, row) -> new DueReminder(rs.getObject("id", UUID.class), rs.getString("description"),
                rs.getTimestamp("due_at").toInstant(), ZoneId.of(rs.getString("time_zone"))), Timestamp.from(now));
        for (var reminder : reminders) {
            var time = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(reminder.zone());
            String content = "Lembrete\n" + TelegramSummaryFormatter.clean(reminder.description(), 500)
                + "\nAgendado para " + time.format(reminder.dueAt()) + " (" + reminder.zone().getId() + ").";
            record("REMINDER", reminder.id(), recipient, reminder.dueAt(), reminderWindow, content, now);
        }

        var summaries = jdbc.query("""
            select s.id, s.summary_date, s.time_zone, s.snapshot_json from summary_runs s
            where s.status = 'COMPLETED' and s.summary_date <= ?
                and not exists (select 1 from telegram_scheduled_notifications n
                    where n.source_type = 'SUMMARY' and n.source_id = s.id)
            order by s.summary_date, s.id limit 20 for update skip locked
            """, (rs, row) -> new DueSummary(rs.getObject("id", UUID.class),
                rs.getDate("summary_date").toLocalDate(), ZoneId.of(rs.getString("time_zone")),
                rs.getString("snapshot_json")), java.sql.Date.valueOf(now.atZone(ZoneId.of("America/Sao_Paulo")).toLocalDate()));
        int count = reminders.size();
        for (var summary : summaries) {
            if (alreadyRecorded("SUMMARY", summary.id())) continue;
            Instant dueAt = summary.date().atTime(br.com.gabinetedigital.summary.SummaryRunService.SEND_TIME).atZone(summary.zone()).toInstant();
            if (dueAt.isAfter(now)) continue;
            // Expired runs do not need parsing; a corrupt old snapshot must not block current notifications.
            java.util.List<TelegramSummaryFormatter.Page> pages = java.util.List.of();
            if (now.isBefore(dueAt.plus(summaryWindow))) {
                try {
                    var snapshot = mapper.readValue(summary.snapshot(), SummarySnapshot.class);
                    if (!snapshot.request().date().equals(summary.date()) || !snapshot.request().timeZone().equals(summary.zone()))
                        throw new IllegalStateException("Snapshot do resumo diverge do agendamento.");
                    boolean dailySources = snapshot.sources().stream().allMatch(source ->
                        source.source() == br.com.gabinetedigital.summary.SummarySourceId.GOOGLE_CALENDAR
                            || source.source() == br.com.gabinetedigital.summary.SummarySourceId.TASKS
                            || source.source() == br.com.gabinetedigital.summary.SummarySourceId.LEGAL_DEADLINES);
                    pages = dailySources ? formatter.pages(snapshot, mapper)
                        : java.util.List.of(new TelegramSummaryFormatter.Page(formatter.format(snapshot), null));
                } catch (RuntimeException invalidSnapshot) {
                    jdbc.update("""
                        insert into telegram_scheduled_notifications
                            (id, source_type, source_id, recipient, status, due_at, expires_at, skip_reason, created_at)
                        values (?, 'SUMMARY', ?, ?, 'FAILED', ?, ?, 'Snapshot do resumo invalido; requer verificacao.', ?)
                        """, UUID.randomUUID(), summary.id(), recipient, Timestamp.from(dueAt),
                        Timestamp.from(dueAt.plus(summaryWindow)), Timestamp.from(now));
                    count++;
                    continue;
                }
            }
            record("SUMMARY", summary.id(), recipient, dueAt, summaryWindow, pages, now);
            count++;
        }
        return count;
    }

    /** Reads narrow due windows for each configured lead time; Calendar remains the source of event times. */
    @Transactional
    public int enqueueUpcomingCalendarEvents(Instant now) {
        if (!telegram.enabled()) return 0;
        String recipient = Long.toString(telegram.requiredAllowedUserId());
        var preferences=jdbc.query("select calendar_id,event_id,minutes_before,notifications_enabled from calendar_notice_preferences",
            (rs,row)->new NoticePreference(rs.getString(1),rs.getString(2),rs.getInt(3),rs.getBoolean(4)));
        var overrides=new java.util.HashMap<String,Integer>();
        var disabled=new java.util.HashSet<String>();
        var leadTimes=new java.util.TreeSet<Integer>(); leadTimes.add(30);
        for(var preference:preferences) {
            if(!preference.enabled()) {disabled.add(preference.calendarId()+":"+preference.eventId());continue;}
            overrides.put(preference.calendarId()+":"+preference.eventId(),preference.minutes());
            leadTimes.add(preference.minutes());
        }
        int count = 0;
        for(int minutes:leadTimes) {
        Duration advance=Duration.ofMinutes(minutes);
        var queryWindow=reminderWindow.compareTo(calendarReminderWindow)>0 ? reminderWindow : calendarReminderWindow;
        var result=calendar.listEvents(new CalendarQuery(now.plus(advance).minus(queryWindow),
            now.plus(advance).plusSeconds(1),timeZone,java.util.List.of()));
        if(result.status()!=IntegrationStatus.AVAILABLE) continue;
        for (CalendarEvent event : result.value()) {
            if (event.allDay()) continue;
            if(disabled.contains(event.calendarId()+":"+event.id())) continue;
            if(overrides.getOrDefault(event.calendarId()+":"+event.id(),30)!=minutes) continue;
            Instant dueAt = event.startsAt().minus(advance);
            if (dueAt.isAfter(now)) continue;
            boolean managed=event.metadata()!=null && event.metadata().activityId()!=null;
            UUID sourceId = UUID.nameUUIDFromBytes((event.calendarId() + ":" + event.id() + ":" + event.startsAt()+(managed?":"+minutes:""))
                .getBytes(StandardCharsets.UTF_8));
            if (alreadyRecorded("CALENDAR_EVENT", sourceId)) continue;
            String time = event.startsAt().atZone(timeZone).format(DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm"));
            String content = (minutes==0 ? "⏰ Compromisso agora\n\n" : "⏰ Compromisso em cerca de "+minutes+" minutos\n\n")
                + TelegramSummaryFormatter.clean(event.title(), 300) + "\n📅 " + time;
            record("CALENDAR_EVENT", sourceId, recipient, dueAt, managed?reminderWindow:calendarReminderWindow, content, now);
            count++;
        }
        }
        return count;
    }

    private record NoticePreference(String calendarId,String eventId,int minutes,boolean enabled) {}

    private void record(String type, UUID sourceId, String recipient, Instant dueAt,
                        Duration window, String content, Instant now) {
        record(type, sourceId, recipient, dueAt, window,
            java.util.List.of(new TelegramSummaryFormatter.Page(content, null)), now);
    }

    private void record(String type, UUID sourceId, String recipient, Instant dueAt,
                        Duration window, java.util.List<TelegramSummaryFormatter.Page> pages, Instant now) {
        if (alreadyRecorded(type, sourceId)) return;
        Instant expiry = dueAt.plus(window);
        boolean expired = !now.isBefore(expiry);
        UUID deliveryId = null;
        if (!expired) {
            for (int index = 0; index < pages.size(); index++) {
                var page = pages.get(index);
                String key = "telegram:scheduled:" + type + ":" + sourceId + (index == 0 ? "" : ":" + index);
                UUID id = deliveries.create(new DeliverySubmission(key, "TELEGRAM", recipient, page.content(),
                    dueAt, 3, page.markup(), expiry)).id();
                if (index == 0) deliveryId = id;
            }
        }
        jdbc.update("""
            insert into telegram_scheduled_notifications
                (id, source_type, source_id, recipient, status, due_at, expires_at, delivery_id, skip_reason, created_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, UUID.randomUUID(), type, sourceId, recipient, expired ? "SKIPPED" : "QUEUED",
            Timestamp.from(dueAt), Timestamp.from(expiry), deliveryId,
            expired ? "Janela de atraso expirada; notificacao nao enviada." : null, Timestamp.from(now));
    }

    private boolean alreadyRecorded(String type, UUID sourceId) {
        // A fresh statement after acquiring the source lock observes a receipt committed by a concurrent poller.
        return jdbc.queryForObject("""
            select count(*) from telegram_scheduled_notifications where source_type = ? and source_id = ?
            """, Integer.class, type, sourceId) > 0;
    }

    private Duration validWindow(Duration window) {
        if (window == null || window.isNegative() || window.isZero() || window.compareTo(Duration.ofDays(7)) > 0)
            throw new IllegalArgumentException("A janela de atraso deve ser positiva e no maximo 7 dias.");
        return window;
    }

    private record DueReminder(UUID id, String description, Instant dueAt, ZoneId zone) {}
    private record DueSummary(UUID id, LocalDate date, ZoneId zone, String snapshot) {}
}
