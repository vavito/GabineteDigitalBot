package br.com.gabinetedigital.activity;

import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.calendar.CalendarGateway;
import br.com.gabinetedigital.integration.tasks.GoogleTasksGateway;
import br.com.gabinetedigital.reminder.ReminderService;
import br.com.gabinetedigital.task.TaskStatus;
import java.time.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Imports are keyed by their original identity; existing Tasks are preserved without further use by the bot. */
@Component
@ConditionalOnProperty(prefix="app.calendar-activities",name="enabled",havingValue="true")
public class LegacyActivityMigration {
    private final ScheduledActivityService activities;
    private final ReminderService reminders;
    private final CalendarGateway calendar;
    private final GoogleTasksGateway tasks;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private boolean taskImportCompleted;
    public LegacyActivityMigration(ScheduledActivityService activities,ReminderService reminders,CalendarGateway calendar,
            GoogleTasksGateway tasks,JdbcTemplate jdbc,ObjectMapper mapper) {
        this.activities=activities;this.reminders=reminders;this.calendar=calendar;this.tasks=tasks;this.jdbc=jdbc;this.mapper=mapper;
    }
    @Scheduled(fixedDelay=60000,initialDelay=15000)
    public void migrate() {
        var local=jdbc.query("""
            select id,description,due_at,time_zone from reminders where status='SCHEDULED' and due_at>?
            order by due_at limit 20
            """,(rs,row)->new LocalReminder(rs.getObject(1,UUID.class),rs.getString(2),rs.getTimestamp(3).toInstant(),rs.getString(4)),java.sql.Timestamp.from(Instant.now().plusSeconds(60)));
        for(var old:local) {
            var a=activities.importActivity("LEGACY_REMINDER",old.id().toString(),new CreateActivity(trim(old.title(),200),old.title(),"REMINDER",
                old.due().atZone(ZoneId.of(old.zone())).toOffsetDateTime().toString(),null,null,old.zone(),true,0,null),null);
            if(a.status().equals("ACTIVE")) reminders.cancel(old.id());
        }
        if(!taskImportCompleted) {
            var result=tasks.listTasks(TaskStatus.PENDING,500);
            if(result.status()==IntegrationStatus.AVAILABLE) {
                for(var task:result.value()) {
                    if(task.dueDate()==null) activities.importUndatedTask(task.id(),trim(task.title(),200),task.notes());
                    else activities.importActivity("GOOGLE_TASKS",task.id(),new CreateActivity(trim(task.title(),200),trim(task.notes(),1000),"TASK",
                        null,null,task.dueDate().toString(),"America/Sao_Paulo",false,null,null),null);
                }
                taskImportCompleted=true;
                org.slf4j.LoggerFactory.getLogger(getClass()).info("Calendar activity migration: Google Tasks imported={}",result.value().size());
            }
        }
        var previous=jdbc.query("""
            select id,parameters_json from pending_actions where action_name='createCalendarEvent' and status='EXECUTED'
            and not exists(select 1 from scheduled_activities a where a.origin='LEGACY_CALENDAR' and a.origin_id=cast(pending_actions.id as varchar))
            order by created_at desc limit 50
            """,(rs,row)->Map.entry(rs.getObject(1,UUID.class),rs.getString(2)));
        for(var old:previous) {
            try {
                String id=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(old.getKey().toString().getBytes(StandardCharsets.UTF_8))).substring(0,32);
                var parameters=mapper.readTree(old.getValue());
                ZoneId zone=ZoneId.of(parameters.path("timeZone").asString("America/Sao_Paulo"));
                if(parameters.path("startsAt").isString() && !OffsetDateTime.parse(parameters.path("startsAt").asString()).toInstant().isAfter(Instant.now())) continue;
                if(parameters.path("allDayDate").isString() && LocalDate.parse(parameters.path("allDayDate").asString()).isBefore(LocalDate.now(zone))) continue;
                var result=calendar.getEvent("primary",id,zone);
                if(result.status()!=IntegrationStatus.AVAILABLE || result.value().isEmpty()) continue;
                var event=result.value().get();
                if(event.allDay() ? event.allDayStartsOn().isBefore(LocalDate.now(zone)) : !event.startsAt().isAfter(Instant.now())) continue;
                Integer advance=event.allDay()?null:parameters.path("reminderMinutesBefore").asInt(30);
                if(!event.allDay() && !event.startsAt().minusSeconds(advance*60L).isAfter(Instant.now())) continue;
                activities.importActivity("LEGACY_CALENDAR",old.getKey().toString(),new CreateActivity(trim(event.title(),200),null,"EVENT",
                    event.allDay()?null:event.startsAt().atZone(zone).toOffsetDateTime().toString(),event.allDay()?null:event.endsAt().atZone(zone).toOffsetDateTime().toString(),
                    event.allDay()?event.allDayStartsOn().toString():null,zone.getId(),!event.allDay(),advance,null),id);
            } catch(Exception ex) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Calendar activity migration: one legacy event could not be imported."); }
        }
    }
    private static String trim(String value,int max){return value==null?null:value.substring(0,Math.min(value.length(),max));}
    private record LocalReminder(UUID id,String title,Instant due,String zone){}
}
