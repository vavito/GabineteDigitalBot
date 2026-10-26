package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.delivery.*;
import br.com.gabinetedigital.integration.*;
import br.com.gabinetedigital.integration.calendar.*;
import br.com.gabinetedigital.reminder.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReminderDeliveryFlowTests {
    final SingleConnectionDataSource dataSource=new SingleConnectionDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL","sa","",true);
    final JdbcTemplate jdbc=new JdbcTemplate(dataSource);
    final CalendarGateway calendar=mock(CalendarGateway.class);
    final List<CalendarEvent> events=new ArrayList<>();
    DeliveryService deliveries;
    TelegramScheduledNotificationService notifications;
    @BeforeEach void setup() throws Exception {
        for(String file:List.of("V8__persistent_deliveries.sql","V9__persistent_reminders.sql","V13__telegram_inline_keyboards.sql")) {
            String schema=new ClassPathResource("db/migration/"+file).getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            for(String sql:schema.split(";")) if(!sql.isBlank()) jdbc.execute(sql);
        }
        jdbc.execute("alter table deliveries add column expires_at timestamp with time zone");
        jdbc.execute("create table calendar_notice_preferences(calendar_id varchar,event_id varchar,minutes_before int,created_at timestamp with time zone,notifications_enabled boolean default true)");
        jdbc.execute("create table telegram_scheduled_notifications(id uuid,source_type varchar,source_id uuid,recipient varchar,status varchar,due_at timestamp with time zone,expires_at timestamp with time zone,delivery_id uuid,skip_reason varchar,created_at timestamp with time zone,unique(source_type,source_id))");
        jdbc.execute("create table summary_runs(id uuid,summary_date date,time_zone varchar,snapshot_json text,status varchar)");
        deliveries=new DeliveryService(jdbc);
        notifications=new TelegramScheduledNotificationService(jdbc,deliveries,new TelegramProperties(true,"fake","123","secret"),
            new ObjectMapper(),mock(TelegramSummaryFormatter.class),calendar,Duration.ofHours(1),Duration.ofHours(6),Duration.ofMinutes(3),"America/Sao_Paulo");
        when(calendar.listEvents(any())).thenAnswer(a->{CalendarQuery q=a.getArgument(0);
            return IntegrationResult.available(events.stream().filter(e->!e.startsAt().isBefore(q.startsAtInclusive()) && e.startsAt().isBefore(q.endsAtExclusive())).toList(),"ok",false);
        });
    }
    @AfterEach void close(){dataSource.destroy();}
    @Test void customFifteenMinuteNoticeReplacesDefaultAndTracksCalendarRescheduling() {
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS), start=now.plusSeconds(1800);
        events.add(new CalendarEvent("event","primary","Lavar carro",start,start.plusSeconds(1800),null,null));
        jdbc.update("insert into calendar_notice_preferences (calendar_id,event_id,minutes_before,created_at) values ('primary','event',15,?)",java.sql.Timestamp.from(now));
        assertThat(notifications.enqueueUpcomingCalendarEvents(now)).isZero();
        assertThat(notifications.enqueueUpcomingCalendarEvents(now.plusSeconds(900))).isEqualTo(1);
        assertThat(notifications.enqueueUpcomingCalendarEvents(now.plusSeconds(901))).isZero();
        assertThat(jdbc.queryForObject("select content from deliveries",String.class)).contains("15 minutos","Lavar carro");
        events.set(0,new CalendarEvent("event","primary","Lavar carro",start.plusSeconds(3600),start.plusSeconds(5400),null,null));
        assertThat(notifications.enqueueUpcomingCalendarEvents(now.plusSeconds(4500))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from deliveries",Integer.class)).isEqualTo(2);
    }
    @Test void standaloneReminderQueuesOnceAndDispatchesOnlyToAllowedUser() {
        Instant now=Instant.now();
        var reminder=new ReminderService(jdbc,deliveries,"America/Sao_Paulo").create(new CreateReminder(UUID.randomUUID(),"Beber água",
            now.plusSeconds(120).atZone(ZoneId.of("America/Sao_Paulo")).toLocalDateTime(),"America/Sao_Paulo"));
        assertThat(notifications.enqueueDue(now)).isZero();
        assertThat(notifications.enqueueDue(now.plusSeconds(121))).isEqualTo(1);
        assertThat(notifications.enqueueDue(now.plusSeconds(122))).isZero();
        assertThat(jdbc.queryForObject("select recipient from deliveries",String.class)).isEqualTo("123");
        assertThat(jdbc.queryForObject("select content from deliveries",String.class)).contains("Beber água");
        // Advance only isolated test delivery eligibility; dispatcher itself uses the real clock.
        jdbc.update("update deliveries set available_at=?",java.sql.Timestamp.from(now.minusSeconds(1)));
        var sent=new ArrayList<DeliveryGateway.DeliveryMessage>();
        var dispatcher=new DeliveryDispatcher(deliveries,message->{sent.add(message);return new DeliveryGateway.SendReceipt("test-1");});
        assertThat(dispatcher.dispatchNext(Duration.ofMinutes(1),Duration.ZERO).orElseThrow().status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(dispatcher.dispatchNext(Duration.ofMinutes(1),Duration.ZERO)).isEmpty();
        assertThat(sent).hasSize(1);assertThat(sent.getFirst().recipient()).isEqualTo("123");
    }
    @Test void cancelledReminderNeverQueuesAndMissingCalendarEventNeverNotifies() {
        Instant now=Instant.now();var service=new ReminderService(jdbc,deliveries,"America/Sao_Paulo");
        var r=service.create(new CreateReminder(UUID.randomUUID(),"Cancelado",now.plusSeconds(120).atZone(ZoneId.of("America/Sao_Paulo")).toLocalDateTime(),null));
        service.cancel(r.id());
        assertThat(notifications.enqueueDue(now.plusSeconds(121))).isZero();
        assertThat(notifications.enqueueUpcomingCalendarEvents(now)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from deliveries",Integer.class)).isZero();
    }
}
