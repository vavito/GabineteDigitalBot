package br.com.gabinetedigital.activity;

import br.com.gabinetedigital.integration.*;
import br.com.gabinetedigital.integration.calendar.*;
import br.com.gabinetedigital.integration.tasks.*;
import br.com.gabinetedigital.task.TaskStatus;
import br.com.gabinetedigital.reminder.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CalendarActivityFlowTests {
    ActivityTestHarness h;
    @BeforeEach void setup() throws Exception {h=new ActivityTestHarness();}
    @AfterEach void close(){h.close();}
    CreateActivity draft(boolean notify,String starts,String date,Integer before) {return new CreateActivity("Comprar tinta",null,"TASK",starts,null,date,"America/Sao_Paulo",notify,before,null);}
    @Test void dateOnlyOptOutDisablesBothChannelsAndDoesNotNeedAnApproval() {
        var a=h.activities.create(UUID.randomUUID(),draft(false,null,h.tomorrow().toString(),null));
        assertThat(a.status()).isEqualTo("ACTIVE");assertThat(a.date()).isEqualTo(h.tomorrow());assertThat(a.notifyEnabled()).isFalse();
        var command=h.calendar.commands.getFirst();assertThat(command.options().notifyEnabled()).isFalse();assertThat(command.options().transparent()).isTrue();
        assertThat(h.jdbc.queryForObject("select notifications_enabled from calendar_notice_preferences",Boolean.class)).isFalse();
        assertThat(h.notices.enqueueUpcomingCalendarEvents(h.tomorrow().atStartOfDay(ZoneId.of(a.timeZone())).toInstant())).isZero();
        verifyNoInteractions(h.approvals);
    }
    @Test void timedOptOutSuppressesInheritedThirtyMinuteTelegramNotice() {
        Instant start=Instant.now().plusSeconds(1800);
        var a=h.activities.create(UUID.randomUUID(),draft(false,start.atOffset(ZoneOffset.UTC).toString(),null,null));
        assertThat(h.notices.enqueueUpcomingCalendarEvents(start.minusSeconds(1800))).isZero();
        assertThat(h.notices.enqueueUpcomingCalendarEvents(start)).isZero();
        assertThat(h.jdbc.queryForObject("select count(*) from deliveries",Integer.class)).isZero();
    }
    @Test void pairedNoticesUseOneActivityAndExactlyOneTelegramDelivery() {
        Instant start=Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var input=new CreateActivity("Consulta",null,"EVENT",start.atOffset(ZoneOffset.UTC).toString(),null,null,"America/Sao_Paulo",true,30,null);
        UUID request=UUID.randomUUID();var a=h.activities.create(request,input);var replay=h.activities.create(request,input);
        assertThat(a.id()).isEqualTo(replay.id());assertThat(h.calendar.actualCreates).isEqualTo(1);
        assertThat(a.endsAt()).isEqualTo(start.plusSeconds(1800));
        assertThat(h.calendar.commands.getFirst().options().minutesBefore()).isEqualTo(30);
        assertThat(h.notices.enqueueUpcomingCalendarEvents(start.minusSeconds(1800))).isEqualTo(1);
        assertThat(h.notices.enqueueUpcomingCalendarEvents(start.minusSeconds(1799))).isZero();
        assertThat(h.jdbc.queryForObject("select count(*) from scheduled_activities",Integer.class)).isEqualTo(1);
        assertThat(h.jdbc.queryForObject("select count(*) from deliveries",Integer.class)).isEqualTo(1);
    }
    @Test void unknownCreationOutcomeRetriesSameCalendarIdentity() {
        h.calendar.loseNextResponse=true;
        var input=draft(false,null,h.tomorrow().toString(),null);
        var first=h.activities.create(UUID.randomUUID(),input);assertThat(first.status()).isEqualTo("PENDING");
        assertThat(h.jdbc.queryForObject("select notifications_enabled from calendar_notice_preferences",Boolean.class)).isFalse();
        var retry=h.activities.synchronize(first.id());assertThat(retry.status()).isEqualTo("ACTIVE");
        assertThat(h.calendar.actualCreates).isEqualTo(1);assertThat(h.calendar.commands).hasSize(2);
        assertThat(h.calendar.commands.get(0).eventId()).isEqualTo(h.calendar.commands.get(1).eventId());
    }
    @Test void dateOnlyWithNotificationIsRejectedBeforeAnyWrite() {
        assertThatThrownBy(()->h.activities.create(UUID.randomUUID(),draft(true,null,h.tomorrow().toString(),0))).hasMessageContaining("só registrar");
        assertThat(h.calendar.actualCreates).isZero();assertThat(h.activities.list(null)).isEmpty();
    }
    @Test void calendarCancellationCancelsQueuedTelegramAndKeepsAuditRecord() {
        Instant start=Instant.now().plusSeconds(120).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var a=h.activities.create(UUID.randomUUID(),draft(true,start.atOffset(ZoneOffset.UTC).toString(),null,0));
        assertThat(h.notices.enqueueUpcomingCalendarEvents(start)).isEqualTo(1);
        h.calendar.events.remove(a.calendarEventId());
        assertThat(h.activities.refresh(a.id()).status()).isEqualTo("CANCELLED");
        assertThat(h.jdbc.queryForObject("select status from deliveries",String.class)).isEqualTo("FAILED");
        assertThat(h.jdbc.queryForObject("select notifications_enabled from calendar_notice_preferences",Boolean.class)).isFalse();
    }
    @Test void calendarTimeAndNotificationChangesUpdateMirrorAndCancelOldQueue() {
        Instant start=Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var a=h.activities.create(UUID.randomUUID(),draft(true,start.atOffset(ZoneOffset.UTC).toString(),null,30));
        h.notices.enqueueUpcomingCalendarEvents(start.minusSeconds(1800));
        h.calendar.events.put(a.calendarEventId(),new CalendarEvent(a.calendarEventId(),"primary",a.title(),start.plusSeconds(3600),start.plusSeconds(3900),null,null,
            new CalendarEventMetadata(false,List.of(15),a.id().toString())));
        var updated=h.activities.refresh(a.id());assertThat(updated.startsAt()).isEqualTo(start.plusSeconds(3600));assertThat(updated.minutesBefore()).isEqualTo(15);
        assertThat(h.jdbc.queryForObject("select status from deliveries",String.class)).isEqualTo("FAILED");
        assertThat(h.notices.enqueueUpcomingCalendarEvents(start.plusSeconds(2700))).isEqualTo(1);
        assertThat(h.jdbc.queryForObject("select count(*) from deliveries",Integer.class)).isEqualTo(2);
    }
    @Test void reschedulePreservesIdentityDurationAndNoticeAndCancelsOldTelegramDelivery() {
        Instant start=Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var old=h.activities.create(UUID.randomUUID(),draft(true,start.atOffset(ZoneOffset.UTC).toString(),null,46));
        h.notices.enqueueUpcomingCalendarEvents(start.minusSeconds(46*60));
        Instant next=start.plusSeconds(3600);
        var updated=h.activities.reschedule(old.id(),next.atOffset(ZoneOffset.UTC).toString(),null);
        assertThat(updated.id()).isEqualTo(old.id());
        assertThat(updated.calendarEventId()).isEqualTo(old.calendarEventId());
        assertThat(updated.startsAt()).isEqualTo(next);
        assertThat(Duration.between(updated.startsAt(),updated.endsAt())).isEqualTo(Duration.between(old.startsAt(),old.endsAt()));
        assertThat(updated.minutesBefore()).isEqualTo(46);
        assertThat(updated.noticeAt()).isEqualTo(next.minusSeconds(46*60));
        assertThat(h.jdbc.queryForObject("select status from deliveries",String.class)).isEqualTo("FAILED");
        h.activities.reschedule(old.id(),next.atOffset(ZoneOffset.UTC).toString(),null);
        assertThat(h.calendar.actualCreates).isEqualTo(1);
        assertThat(h.calendar.events).hasSize(1);
        assertThat(h.notices.enqueueUpcomingCalendarEvents(updated.noticeAt())).isEqualTo(1);
    }
    @Test void rescheduleRejectsPastNoticeWithoutMovingTheEvent() {
        Instant start=Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var old=h.activities.create(UUID.randomUUID(),draft(true,start.atOffset(ZoneOffset.UTC).toString(),null,60));
        assertThatThrownBy(()->h.activities.reschedule(old.id(),Instant.now().plusSeconds(300).atOffset(ZoneOffset.UTC).toString(),null))
            .hasMessageContaining("aviso já teria passado");
        assertThat(h.calendar.events.get(old.calendarEventId()).startsAt()).isEqualTo(start);
        assertThat(h.tools.definitions(0)).extracting(t->t.get("name")).doesNotContain("rescheduleActivity");
    }
    @Test void authorizedToolReschedulesAndConfirmsTheNewTime() {
        Instant start=Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var old=h.activities.create(UUID.randomUUID(),draft(true,start.atOffset(ZoneOffset.UTC).toString(),null,14));
        var parameters=new LinkedHashMap<String,Object>();
        parameters.put("activityId",old.id().toString());parameters.put("startsAt",start.plusSeconds(3600).atOffset(ZoneOffset.UTC).toString());parameters.put("endsAt",null);
        var args=h.mapper.writeValueAsString(parameters);
        var call=new br.com.gabinetedigital.ai.LlmGateway.ToolCall("reschedule-test","rescheduleActivity",args);
        assertThat(h.tools.execute(UUID.randomUUID(),call,0).success()).isFalse();
        var result=h.tools.execute(UUID.randomUUID(),call,123);
        assertThat(result.success()).as(result.message()).isTrue();
        assertThat(br.com.gabinetedigital.ai.AssistantToolResultFormatter.format(List.of(result)))
            .contains("Horário atualizado", "Avisos no Telegram e no Google Agenda");
        assertThat(h.calendar.actualCreates).isEqualTo(1);
    }
    @Test void undatedTaskCanBeAssignedADateWithoutDuplicatingTheRecord() {
        h.activities.importUndatedTask("task-1","Comprar tinta",null);
        var old=h.activities.list("NEEDS_DATE").getFirst();
        var a=h.activities.create(UUID.randomUUID(),new CreateActivity(old.title(),null,"TASK",null,null,h.tomorrow().toString(),null,false,null,old.id()));
        assertThat(a.id()).isEqualTo(old.id());assertThat(a.status()).isEqualTo("ACTIVE");
        assertThat(h.activities.list(null)).hasSize(1);assertThat(h.calendar.actualCreates).isEqualTo(1);
    }
    @Test void legacyImportsAreIdempotentAndPreserveNotificationChoices() {
        Instant due=Instant.now().plusSeconds(3600);
        var old=h.reminders.create(new CreateReminder(UUID.randomUUID(),"Lembrete antigo",due.atZone(ZoneId.of("America/Sao_Paulo")).toLocalDateTime(),null));
        var migration=new LegacyActivityMigration(h.activities,h.reminders,h.calendar,h.jdbc,h.mapper);
        migration.migrate();migration.migrate();
        assertThat(h.activities.list(null)).hasSize(1);
        assertThat(h.reminders.find(old.id()).orElseThrow().status()).isEqualTo(ReminderStatus.CANCELLED);
        assertThat(h.calendar.actualCreates).isEqualTo(1);
        verifyNoInteractions(h.tasks);
    }
    @Test void unifiedToolsHideOldPathsAndRequireAuthorizedIdentity() {
        assertThat(h.tools.definitions(123)).extracting(t->t.get("name")).contains("scheduleActivity","listActivities")
            .doesNotContain("createTask","listTasks","completeTask","createReminder","createCalendarEvent");
        assertThat(h.tools.definitions(0)).extracting(t->t.get("name")).doesNotContain("scheduleActivity","listActivities");
    }
    @Test void legacyCalendarImportConfiguresNativeAlertOnTheSameEvent() throws Exception {
        UUID action=UUID.randomUUID();
        String eventId=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(action.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))).substring(0,32);
        Instant start=Instant.now().plusSeconds(7200);
        var parameters=new LinkedHashMap<String,Object>();parameters.put("title","Consulta");parameters.put("startsAt",start.atOffset(ZoneOffset.UTC).toString());
        parameters.put("endsAt",start.plusSeconds(1800).atOffset(ZoneOffset.UTC).toString());parameters.put("timeZone","America/Sao_Paulo");
        parameters.put("allDayDate",null);parameters.put("description",null);parameters.put("reminderMinutesBefore",15);
        h.jdbc.update("insert into pending_actions(id,action_name,status,created_at,parameters_json) values (?,'createCalendarEvent','EXECUTED',?,?)",
            action,java.sql.Timestamp.from(Instant.now()),h.mapper.writeValueAsString(parameters));
        h.calendar.events.put(eventId,new CalendarEvent(eventId,"primary","Consulta",start,start.plusSeconds(1800),null,null));
        var migration=new LegacyActivityMigration(h.activities,h.reminders,h.calendar,h.jdbc,h.mapper);
        migration.migrate();migration.migrate();
        assertThat(h.activities.list(null)).hasSize(1);assertThat(h.activities.list(null).getFirst().calendarEventId()).isEqualTo(eventId);
        assertThat(h.calendar.actualCreates).isZero();assertThat(h.calendar.events).hasSize(1);
        assertThat(h.calendar.events.get(eventId).metadata().reminderMinutes()).containsExactly(15);
    }
}
