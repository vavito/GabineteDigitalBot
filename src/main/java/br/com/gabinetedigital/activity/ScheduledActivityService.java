package br.com.gabinetedigital.activity;

import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.calendar.*;
import br.com.gabinetedigital.ai.ToolCallIdentity;
import br.com.gabinetedigital.delivery.DeliveryService;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Durable local intent + deterministic Calendar identity. Network requests never hold database locks. */
@Service
public class ScheduledActivityService {
    private static final RowMapper<ScheduledActivity> MAPPER=ScheduledActivityService::map;
    private final JdbcTemplate jdbc;
    private final CalendarGateway calendar;
    private final DeliveryService deliveries;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;
    private final ZoneId defaultZone;

    public ScheduledActivityService(JdbcTemplate jdbc,CalendarGateway calendar,DeliveryService deliveries,ObjectMapper mapper,
            PlatformTransactionManager transactions,@Value("${app.reminders.time-zone:America/Sao_Paulo}") String zone) {
        this.jdbc=jdbc;this.calendar=calendar;this.deliveries=deliveries;this.mapper=mapper;
        this.tx=new TransactionTemplate(transactions);this.defaultZone=ZoneId.of(zone);
    }

    public ScheduledActivity create(UUID requestId,CreateActivity request) {
        var draft=normalize(request);
        UUID id=request.activityId()==null ? UUID.nameUUIDFromBytes((requestId+":"+ToolCallIdentity.key(mapper,"activity",mapper.writeValueAsString(draft))).getBytes(StandardCharsets.UTF_8)) : request.activityId();
        if(request.activityId()!=null) {
            tx.executeWithoutResult(t->{
                var previous=required(id,true);
                if(!previous.status().equals("NEEDS_DATE")) throw new IllegalArgumentException("Essa atividade já tem data. Consulte a agenda antes de propor outra alteração.");
                jdbc.update("delete from scheduled_activities where id=?",id);
                stage(id,requestId,draft,previous.origin(),previous.originId(),previous.calendarEventId());
            });
        } else stage(id,requestId,draft,"USER",null,null);
        return synchronize(id);
    }

    public ScheduledActivity importActivity(String origin,String originId,CreateActivity request,String existingEventId) {
        UUID id=UUID.nameUUIDFromBytes(("calendar-import:"+origin+":"+originId).getBytes(StandardCharsets.UTF_8));
        if(find(id).isEmpty()) stage(id,id,normalize(request),origin,originId,existingEventId);
        return synchronize(id);
    }

    public void importUndatedTask(String sourceId,String title,String notes) {
        UUID id=UUID.nameUUIDFromBytes(("calendar-import:GOOGLE_TASKS:"+sourceId).getBytes(StandardCharsets.UTF_8));
        tx.executeWithoutResult(t->{
            if(find(id).isPresent()) return;
            Instant now=Instant.now();
            jdbc.update("""
                insert into scheduled_activities (id,source_request_id,parameters_json,title,description,kind,time_zone,notify_enabled,
                    calendar_id,calendar_event_id,status,origin,origin_id,next_sync_at,created_at,updated_at)
                values (?,?,'{}',?,?,'TASK',?,false,'primary',?,'NEEDS_DATE','GOOGLE_TASKS',?,?,?,?)
                """,id,id,cleanTitle(title),bounded(notes,1000),defaultZone.getId(),eventId(id),sourceId,stamp(now),stamp(now),stamp(now));
        });
    }

    private void stage(UUID id,UUID requestId,CreateActivity draft,String origin,String originId,String existingEvent) {
        tx.executeWithoutResult(t->{
            if(find(id).isPresent()) return;
            Instant now=Instant.now();String externalId=existingEvent==null ? eventId(id) : existingEvent;
            jdbc.update("""
                insert into scheduled_activities (id,source_request_id,parameters_json,title,description,kind,starts_at,ends_at,scheduled_date,
                    time_zone,notify_enabled,minutes_before,calendar_id,calendar_event_id,status,origin,origin_id,next_sync_at,created_at,updated_at)
                values (?,?,?,?,?,?,?,?,?,?,?,?,'primary',?,'PENDING',?,?,?,?,?)
                """,id,requestId,mapper.writeValueAsString(draft),draft.title(),draft.description(),draft.kind(),
                stamp(instant(draft.startsAt())),stamp(instant(draft.endsAt())),draft.date()==null?null:java.sql.Date.valueOf(draft.date()),
                draft.timeZone(),draft.notifyEnabled(),draft.reminderMinutesBefore(),externalId,origin,originId,stamp(now),stamp(now),stamp(now));
            // Suppress inherited Telegram defaults while a new event is being created.
            if(jdbc.queryForObject("select count(*) from calendar_notice_preferences where calendar_id='primary' and event_id=?",Integer.class,externalId)==0)
                jdbc.update("insert into calendar_notice_preferences (calendar_id,event_id,minutes_before,notifications_enabled,created_at) values ('primary',?,0,false,?)",externalId,stamp(now));
        });
    }

    public Optional<ScheduledActivity> find(UUID id) {
        return jdbc.query("select * from scheduled_activities where id=?",MAPPER,id).stream().findFirst();
    }
    private ScheduledActivity required(UUID id,boolean lock) {
        return jdbc.query("select * from scheduled_activities where id=?"+(lock?" for update":""),MAPPER,id).stream().findFirst().orElseThrow();
    }

    public ScheduledActivity synchronize(UUID id) {
        var activity=required(id,false);
        if(!activity.status().equals("PENDING")) return activity;
        var zone=ZoneId.of(activity.timeZone());
        var options=new CalendarEventOptions(activity.notifyEnabled(),activity.minutesBefore(),!activity.kind().equals("EVENT"),id.toString());
        br.com.gabinetedigital.integration.IntegrationResult<CalendarEvent> result;
        try {
            if(activity.origin().equals("LEGACY_CALENDAR")) {
                var existing=calendar.getEvent(activity.calendarId(),activity.calendarEventId(),zone);
                if(existing.status()==IntegrationStatus.AVAILABLE && existing.value().isEmpty()) return cancelMirror(id);
                if(existing.status()!=IntegrationStatus.AVAILABLE) return failedSync(id,existing.message());
                result=calendar.configureEvent(activity.calendarId(),activity.calendarEventId(),zone,options);
            } else result=calendar.createEvent(new CreateCalendarEventCommand(activity.calendarEventId(),activity.title(),activity.description(),
                activity.startsAt(),activity.endsAt(),activity.date(),zone,options));
        } catch(RuntimeException error) { return failedSync(id,"Não foi possível confirmar a sincronização com a Agenda."); }
        if(result.status()!=IntegrationStatus.AVAILABLE) return failedSync(id,result.message());
        return applyRemote(id,result.value());
    }

    public ScheduledActivity reschedule(UUID id, String startsAt, String endsAt) {
        // Reconcile changes made directly in Calendar before preserving duration and notice settings.
        var refreshed = refresh(id);
        if (!refreshed.status().equals("ACTIVE") || refreshed.lastError() != null)
            throw new IllegalArgumentException("Não consegui conferir a atividade na Agenda. Tente novamente.");
        return tx.execute(transaction -> {
            var activity = required(id, true);
            if (!activity.status().equals("ACTIVE") || activity.startsAt() == null)
                throw new IllegalArgumentException("Escolha uma atividade ativa com horário definido.");
            Instant start = OffsetDateTime.parse(startsAt).toInstant();
            Instant end = endsAt == null ? start.plus(Duration.between(activity.startsAt(), activity.endsAt()))
                : OffsetDateTime.parse(endsAt).toInstant();
            if (!start.isAfter(Instant.now()) || !end.isAfter(start))
                throw new IllegalArgumentException("O novo início deve estar no futuro e o fim deve ser depois do início.");
            if (activity.notifyEnabled() && !start.minusSeconds(activity.minutesBefore() * 60L).isAfter(Instant.now()))
                throw new IllegalArgumentException("Mantendo a antecedência atual, o aviso já teria passado. Ajuste o aviso antes de mudar o horário.");
            var result = calendar.rescheduleEvent(activity.calendarId(), activity.calendarEventId(),
                ZoneId.of(activity.timeZone()), start, end);
            if (result.status() != IntegrationStatus.AVAILABLE) throw new IllegalArgumentException(result.message());
            return applyRemote(id, result.value());
        });
    }

    public ScheduledActivity updateNotice(UUID id, int minutesBefore) {
        if (minutesBefore < 0 || minutesBefore > 10080)
            throw new IllegalArgumentException("A antecedência deve estar entre 0 e 10080 minutos.");
        return tx.execute(transaction -> {
            var activity = required(id, true);
            if (!activity.status().equals("ACTIVE") || activity.startsAt() == null)
                throw new IllegalArgumentException("Escolha uma atividade ativa com horário definido.");
            if (!activity.startsAt().minusSeconds(minutesBefore * 60L).isAfter(Instant.now()))
                throw new IllegalArgumentException("O novo horário do aviso já passou.");
            var options = new CalendarEventOptions(true, minutesBefore, !activity.kind().equals("EVENT"), id.toString());
            var result = calendar.configureEvent(activity.calendarId(), activity.calendarEventId(),
                ZoneId.of(activity.timeZone()), options);
            if (result.status() != IntegrationStatus.AVAILABLE)
                throw new IllegalArgumentException(result.message());
            return applyRemote(id, result.value());
        });
    }

    private ScheduledActivity failedSync(UUID id,String message) {
        return tx.execute(t->{
            var activity=required(id,true);
            if(!activity.status().equals("PENDING")) return activity;
            long delay=Math.min(300,5L << Math.min(activity.syncAttempts(),6));
            jdbc.update("update scheduled_activities set sync_attempts=sync_attempts+1,last_error=?,next_sync_at=?,updated_at=? where id=?",
                bounded(message,500),stamp(Instant.now().plusSeconds(delay)),stamp(Instant.now()),id);
            return required(id,false);
        });
    }

    public ScheduledActivity refresh(UUID id) {
        var activity=required(id,false);
        if(activity.status().equals("PENDING")) return synchronize(id);
        if(!activity.status().equals("ACTIVE")) return activity;
        return tx.execute(transaction -> {
            var current = required(id, true);
            if (!current.status().equals("ACTIVE")) return current;
            var result = calendar.getEvent(current.calendarId(), current.calendarEventId(), ZoneId.of(current.timeZone()));
            if (result.status() != IntegrationStatus.AVAILABLE) {
                jdbc.update("update scheduled_activities set last_error=?,next_sync_at=? where id=?",
                    bounded(result.message(), 500), stamp(Instant.now().plusSeconds(60)), id);
                return required(id, false);
            }
            return result.value().isEmpty() ? cancelMirror(id) : applyRemote(id, result.value().get());
        });
    }

    private ScheduledActivity cancelMirror(UUID id) {
        return tx.execute(t->{
            var old=required(id,true);cancelQueued(old);
            jdbc.update("update scheduled_activities set status='CANCELLED',notify_enabled=false,minutes_before=null,last_sync_at=?,updated_at=? where id=?",stamp(Instant.now()),stamp(Instant.now()),id);
            setPreference(old.calendarId(),old.calendarEventId(),false,0);
            return required(id,false);
        });
    }

    public ScheduledActivity applyRemote(UUID id,CalendarEvent event) {
        return tx.execute(t->{
            var old=required(id,true);
            if(!old.calendarId().equals(event.calendarId()) || !old.calendarEventId().equals(event.id())) throw new IllegalArgumentException("Evento não pertence à atividade.");
            boolean notify=old.notifyEnabled();Integer advance=old.minutesBefore();
            var meta=event.metadata();
            if(meta!=null && !meta.useDefaultReminders()) {
                var minutes=meta.reminderMinutes().stream().filter(m->m>=0 && m<=10080).toList();
                notify=!minutes.isEmpty();advance=notify ? (advance!=null && minutes.contains(advance) ? advance : Collections.max(minutes)) : null;
            }
            boolean changed=!Objects.equals(old.startsAt(),event.startsAt()) || !Objects.equals(old.date(),event.allDayStartsOn())
                || notify!=old.notifyEnabled() || !Objects.equals(advance,old.minutesBefore());
            if(changed) cancelQueued(old);
            jdbc.update("""
                update scheduled_activities set title=?,starts_at=?,ends_at=?,scheduled_date=?,notify_enabled=?,minutes_before=?,
                    status='ACTIVE',last_error=null,last_sync_at=?,next_sync_at=?,updated_at=? where id=?
                """,cleanTitle(event.title()),stamp(event.startsAt()),stamp(event.endsAt()),event.allDayStartsOn()==null?null:java.sql.Date.valueOf(event.allDayStartsOn()),
                notify,advance,stamp(Instant.now()),stamp(Instant.now().plusSeconds(notify?60:900)),stamp(Instant.now()),id);
            setPreference(event.calendarId(),event.id(),notify,advance==null?0:advance);
            return required(id,false);
        });
    }

    private void setPreference(String calendarId,String eventId,boolean enabled,int minutes) {
        int changed=jdbc.update("update calendar_notice_preferences set notifications_enabled=?,minutes_before=? where calendar_id=? and event_id=?",enabled,minutes,calendarId,eventId);
        if(changed==0) jdbc.update("insert into calendar_notice_preferences (calendar_id,event_id,minutes_before,notifications_enabled,created_at) values (?,?,?,?,?)",calendarId,eventId,minutes,enabled,stamp(Instant.now()));
    }

    private void cancelQueued(ScheduledActivity old) {
        if(old.startsAt()==null) return;
        UUID source=UUID.nameUUIDFromBytes((old.calendarId()+":"+old.calendarEventId()+":"+old.startsAt()+":"+old.minutesBefore()).getBytes(StandardCharsets.UTF_8));
        var ids=jdbc.query("""
            select d.id from telegram_scheduled_notifications n join deliveries d on d.id=n.delivery_id
            where n.source_type='CALENDAR_EVENT' and n.source_id=? and d.status='PENDING' for update
            """,(rs,row)->rs.getObject(1,UUID.class),source);
        ids.forEach(deliveries::cancelBeforeSend);
    }

    public int synchronizeBatch() {
        var ids=jdbc.query("""
            select id from scheduled_activities where next_sync_at<=? and
            (status='PENDING' or (status='ACTIVE' and (starts_at>=? or scheduled_date>=?)))
            order by next_sync_at,id limit 20
            """,(rs,row)->rs.getObject(1,UUID.class),stamp(Instant.now()),stamp(Instant.now().minusSeconds(86400)),java.sql.Date.valueOf(LocalDate.now(defaultZone).minusDays(1)));
        for(UUID id:ids) refresh(id);
        return ids.size();
    }

    public List<ScheduledActivity> list(String status) {
        if(status!=null && !Set.of("PENDING","ACTIVE","CANCELLED","NEEDS_DATE").contains(status)) throw new IllegalArgumentException("Situação inválida.");
        return status==null ? jdbc.query("select * from scheduled_activities order by updated_at desc,id limit 50",MAPPER)
            : jdbc.query("select * from scheduled_activities where status=? order by updated_at desc,id limit 50",MAPPER,status);
    }

    private CreateActivity normalize(CreateActivity input) {
        if(input==null || input.notifyEnabled()==null || !Set.of("TASK","EVENT","REMINDER").contains(input.kind()==null?"":input.kind())) throw new IllegalArgumentException("Informe a atividade e a escolha de aviso.");
        String title=cleanTitle(input.title());
        if(input.description()!=null && input.description().length()>1000) throw new IllegalArgumentException("Descrição muito longa.");
        ZoneId zone=input.timeZone()==null || input.timeZone().isBlank() ? defaultZone : ZoneId.of(input.timeZone());
        boolean timed=input.startsAt()!=null;boolean dated=input.date()!=null;
        if(timed==dated || !timed && input.endsAt()!=null) throw new IllegalArgumentException("Informe horário ou data da atividade.");
        if(dated) {
            LocalDate day=LocalDate.parse(input.date());
            if(input.notifyEnabled()) throw new IllegalArgumentException("Qual horário você prefere para o aviso? Você também pode escolher só registrar, sem aviso.");
            return new CreateActivity(title,input.description(),input.kind(),null,null,day.toString(),zone.getId(),false,null,input.activityId());
        }
        OffsetDateTime start=OffsetDateTime.parse(input.startsAt());
        OffsetDateTime end=input.endsAt()==null ? start.plusMinutes(input.kind().equals("EVENT")?30:5) : OffsetDateTime.parse(input.endsAt());
        if(!end.isAfter(start)) throw new IllegalArgumentException("O fim precisa ser posterior ao início.");
        Integer advance=null;
        if(input.notifyEnabled()) {
            advance=input.reminderMinutesBefore()==null ? (input.kind().equals("EVENT")?30:0) : input.reminderMinutesBefore();
            if(advance<0 || advance>10080) throw new IllegalArgumentException("Este bot aceita avisos de 0 a 10080 minutos (7 dias) antes da atividade. Escolha uma antecedência dentro desse intervalo.");
            if(input.reminderMinutesBefore()==null && !start.minusMinutes(advance).toInstant().isAfter(Instant.now())) advance=0;
            if(!start.minusMinutes(advance).toInstant().isAfter(Instant.now())) throw new IllegalArgumentException("O horário do aviso já passou. Escolha outro horário ou só registre sem aviso.");
        }
        return new CreateActivity(title,input.description(),input.kind(),start.toString(),end.toString(),null,zone.getId(),input.notifyEnabled(),advance,input.activityId());
    }
    private static String cleanTitle(String text) {if(text==null || text.isBlank() || text.length()>200) throw new IllegalArgumentException("Título inválido.");return text.strip();}
    private static String bounded(String text,int max){return text==null?null:text.substring(0,Math.min(max,text.length()));}
    private static String eventId(UUID id){return id.toString().replace("-","");}
    private static Instant instant(String text){return text==null?null:OffsetDateTime.parse(text).toInstant();}
    private static Timestamp stamp(Instant value){return value==null?null:Timestamp.from(value);}
    private static ScheduledActivity map(ResultSet rs,int row) throws SQLException {
        return new ScheduledActivity(rs.getObject("id",UUID.class),rs.getObject("source_request_id",UUID.class),rs.getString("title"),rs.getString("description"),
            rs.getString("kind"),time(rs,"starts_at"),time(rs,"ends_at"),rs.getDate("scheduled_date")==null?null:rs.getDate("scheduled_date").toLocalDate(),
            rs.getString("time_zone"),rs.getBoolean("notify_enabled"),(Integer)rs.getObject("minutes_before"),rs.getString("calendar_id"),rs.getString("calendar_event_id"),
            rs.getString("status"),rs.getString("origin"),rs.getString("origin_id"),rs.getInt("sync_attempts"),time(rs,"last_sync_at"),rs.getString("last_error"));
    }
    private static Instant time(ResultSet rs,String name) throws SQLException{return rs.getTimestamp(name)==null?null:rs.getTimestamp(name).toInstant();}
}
