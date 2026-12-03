package br.com.gabinetedigital.activity;

import br.com.gabinetedigital.ai.*;
import br.com.gabinetedigital.approval.*;
import br.com.gabinetedigital.business.*;
import br.com.gabinetedigital.conversation.*;
import br.com.gabinetedigital.delivery.*;
import br.com.gabinetedigital.expense.*;
import br.com.gabinetedigital.finance.*;
import br.com.gabinetedigital.integration.*;
import br.com.gabinetedigital.integration.calendar.*;
import br.com.gabinetedigital.integration.gmail.GmailGateway;
import br.com.gabinetedigital.integration.tasks.*;
import br.com.gabinetedigital.reminder.*;
import br.com.gabinetedigital.telegram.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.Mockito.*;

final class ActivityTestHarness implements AutoCloseable {
    final SingleConnectionDataSource ds=new SingleConnectionDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL","sa","",true);
    final JdbcTemplate jdbc=new JdbcTemplate(ds);
    final ObjectMapper mapper=new ObjectMapper();
    final FakeCalendar calendar=new FakeCalendar();
    final DeliveryService deliveries;
    final ScheduledActivityService activities;
    final ConversationIntentService intents;
    final ReminderService reminders;
    final TelegramScheduledNotificationService notices;
    final GoogleTasksGateway tasks=mock(GoogleTasksGateway.class);
    final ApprovalService approvals=mock(ApprovalService.class);
    final ToolRegistry tools;
    final UUID conversationId=UUID.randomUUID();
    final List<Map<String,Object>> history=new ArrayList<>();
    final ConversationContext context=mock(ConversationContext.class);
    final AssistantRequestStore store=mock(AssistantRequestStore.class);
    boolean omitHistory;
    ActivityTestHarness() throws Exception {
        jdbc.execute("create table conversations(id uuid primary key)");jdbc.update("insert into conversations values (?)",conversationId);
        jdbc.execute("create table conversation_intents(conversation_id uuid primary key,state_json text,source_request_id uuid,updated_at timestamp with time zone,expires_at timestamp with time zone)");
        jdbc.execute("create table pending_actions(id uuid,source_request_id uuid,action_name varchar,status varchar,expires_at timestamp with time zone,created_at timestamp with time zone,parameters_json text)");
        jdbc.execute("create table calendar_notice_preferences(calendar_id varchar(300),event_id varchar(300),minutes_before int,created_at timestamp with time zone,primary key(calendar_id,event_id))");
        var migration=mock(org.flywaydb.core.api.migration.Context.class);when(migration.getConnection()).thenReturn(ds.getConnection());
        new db.migration.V26__calendar_activities().migrate(migration);
        for(String file:List.of("V8__persistent_deliveries.sql","V9__persistent_reminders.sql","V13__telegram_inline_keyboards.sql")) {
            String schema=new ClassPathResource("db/migration/"+file).getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            for(String sql:schema.split(";")) if(!sql.isBlank()) jdbc.execute(sql);
        }
        jdbc.execute("alter table deliveries add column expires_at timestamp with time zone");
        jdbc.execute("create table telegram_scheduled_notifications(id uuid primary key,source_type varchar,source_id uuid,recipient varchar,status varchar,due_at timestamp with time zone,expires_at timestamp with time zone,delivery_id uuid,skip_reason varchar,created_at timestamp with time zone,unique(source_type,source_id))");
        jdbc.execute("create table summary_runs(id uuid,summary_date date,time_zone varchar,snapshot_json text,status varchar)");
        deliveries=new DeliveryService(jdbc);
        activities=new ScheduledActivityService(jdbc,calendar,deliveries,mapper,new DataSourceTransactionManager(ds),"America/Sao_Paulo");
        reminders=new ReminderService(jdbc,deliveries,"America/Sao_Paulo");
        intents=new ConversationIntentService(jdbc,mapper);
        notices=new TelegramScheduledNotificationService(jdbc,deliveries,new TelegramProperties(true,"fake","123","secret"),mapper,
            mock(TelegramSummaryFormatter.class),calendar,Duration.ofHours(1),Duration.ofHours(6),Duration.ofMinutes(3),"America/Sao_Paulo");
        tools=new ToolRegistry(mapper,jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator(),mock(BusinessService.class),
            mock(ExpenseRepository.class),mock(ExpenseService.class),tasks,new ActionPolicyCatalog(mapper),approvals,calendar,mock(GmailGateway.class),
            mock(ExpenseMetricsService.class),mock(GoogleFinanceSpreadsheetGateway.class),reminders,"America/Sao_Paulo",false,true,false);
        tools.configureIntentService(intents,true);tools.configureActivities(activities,true);
        AtomicInteger turns=new AtomicInteger();Map<UUID,String> messages=new HashMap<>();
        when(store.claim(any(),any(),anyString())).thenAnswer(a->{UUID id=a.getArgument(0);messages.put(id,a.getArgument(2));return new AssistantRequestStore.Claim(conversationId,turns.incrementAndGet(),Optional.empty());});
        doAnswer(a->{AssistantResult r=a.getArgument(0);history.add(Map.of("role","user","content",messages.get(r.requestId())));
            history.add(Map.of("role","assistant","content",r.text()+"\nResultados reais: "+mapper.writeValueAsString(r.toolResults())));return null;
        }).when(store).finish(any());
        when(context.before(any(),anyLong())).thenAnswer(a->new ConversationContext.Window(omitHistory?List.of():List.copyOf(history),turns.get()-1,false));
        when(tasks.listTasks(any(),anyInt())).thenReturn(IntegrationResult.available(List.of(),"ok",false));
    }
    AssistantService assistant(LlmGateway gateway) throws Exception {
        var a=new AssistantService(gateway,tools,new AiProperties("openai","gpt-6.1-sol","low","",10,4096,120000,120),store,mapper,context);
        a.configureIntentService(intents);return a;
    }
    public void close(){ds.destroy();}
    LocalDate tomorrow(){return LocalDate.now(ZoneId.of("America/Sao_Paulo")).plusDays(1);}
    static class FakeCalendar implements CalendarGateway {
        final Map<String,CalendarEvent> events=new LinkedHashMap<>();
        final List<CreateCalendarEventCommand> commands=new ArrayList<>();
        boolean loseNextResponse;
        int actualCreates;
        public IntegrationResult<List<CalendarEvent>> listEvents(CalendarQuery q) {
            return IntegrationResult.available(events.values().stream().filter(e->{Instant start=e.allDay()?e.allDayStartsOn().atStartOfDay(q.timeZone()).toInstant():e.startsAt();
                return !start.isBefore(q.startsAtInclusive()) && start.isBefore(q.endsAtExclusive());}).toList(),"ok",false);
        }
        public IntegrationResult<CalendarEvent> createEvent(CreateCalendarEventCommand c) {
            commands.add(c);
            if(!events.containsKey(c.eventId())) {
                actualCreates++;
                events.put(c.eventId(),new CalendarEvent(c.eventId(),"primary",c.title(),c.startsAt(),c.endsAt(),c.allDayDate(),
                    c.allDayDate()==null?null:c.allDayDate().plusDays(1),metadata(c.options())));
            }
            if(loseNextResponse) {loseNextResponse=false;return IntegrationResult.error("Resposta perdida depois da criação.");}
            return IntegrationResult.available(events.get(c.eventId()),"ok",false);
        }
        public IntegrationResult<Optional<CalendarEvent>> getEvent(String cal,String id,ZoneId zone) {return IntegrationResult.available(Optional.ofNullable(events.get(id)),"ok",false);}
        public IntegrationResult<CalendarEvent> configureEvent(String cal,String id,ZoneId zone,CalendarEventOptions options) {
            var old=events.get(id);if(old==null)return IntegrationResult.error("Ausente");
            var updated=new CalendarEvent(old.id(),old.calendarId(),old.title(),old.startsAt(),old.endsAt(),old.allDayStartsOn(),old.allDayEndsOnExclusive(),metadata(options));
            events.put(id,updated);return IntegrationResult.available(updated,"ok",false);
        }
        public IntegrationResult<CalendarEvent> rescheduleEvent(String cal,String id,ZoneId zone,Instant start,Instant end) {
            var old=events.get(id);if(old==null)return IntegrationResult.error("Ausente");
            var updated=new CalendarEvent(id,cal,old.title(),start,end,null,null,old.metadata());
            events.put(id,updated);return IntegrationResult.available(updated,"ok",false);
        }
        static CalendarEventMetadata metadata(CalendarEventOptions o){return o==null?null:new CalendarEventMetadata(false,o.notifyEnabled()?List.of(o.minutesBefore()):List.of(),o.activityId());}
    }
}
