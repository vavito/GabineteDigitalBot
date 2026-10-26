package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.approval.*;
import br.com.gabinetedigital.business.*;
import br.com.gabinetedigital.conversation.*;
import br.com.gabinetedigital.delivery.*;
import br.com.gabinetedigital.expense.*;
import br.com.gabinetedigital.finance.*;
import br.com.gabinetedigital.integration.*;
import br.com.gabinetedigital.integration.calendar.*;
import br.com.gabinetedigital.integration.gmail.*;
import br.com.gabinetedigital.integration.tasks.*;
import br.com.gabinetedigital.reminder.*;
import br.com.gabinetedigital.task.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NaturalLanguageAssistantTests {
    final ObjectMapper mapper=new ObjectMapper();
    final UUID conversationId=UUID.randomUUID();
    final JdbcTemplate jdbc=new JdbcTemplate(new SingleConnectionDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL","sa","",true));
    final ConversationContext context=mock(ConversationContext.class);
    final AssistantRequestStore store=mock(AssistantRequestStore.class);
    final ApprovalService approvals=mock(ApprovalService.class);
    final GoogleTasksGateway googleTasks=mock(GoogleTasksGateway.class);
    final CalendarGateway calendar=mock(CalendarGateway.class);
    final List<Map<String,Object>> history=new ArrayList<>();
    final List<String> proposals=new ArrayList<>();
    final AtomicInteger turns=new AtomicInteger();
    ConversationIntentService intents;
    ToolRegistry tools;
    boolean omitHistory;

    @AfterEach void closeDatabase(){ ((SingleConnectionDataSource)jdbc.getDataSource()).destroy(); }
    @BeforeEach void setup() throws Exception {
        jdbc.execute("create table conversations(id uuid primary key)");
        jdbc.update("insert into conversations values (?)",conversationId);
        jdbc.execute("create table conversation_intents(conversation_id uuid primary key,state_json text,source_request_id uuid,updated_at timestamp with time zone,expires_at timestamp with time zone)");
        jdbc.execute("create table pending_actions(source_request_id uuid,action_name varchar,status varchar,expires_at timestamp with time zone,created_at timestamp with time zone)");
        String reminderSchema=new ClassPathResource("db/migration/V9__persistent_reminders.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        for(String sql:reminderSchema.split(";")) if(!sql.isBlank()) jdbc.execute(sql);
        intents=new ConversationIntentService(jdbc,mapper);
        var reminders=new ReminderService(jdbc,mock(DeliveryService.class),"America/Sao_Paulo");
        tools=new ToolRegistry(mapper,jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator(),
            mock(BusinessService.class),mock(ExpenseRepository.class),mock(ExpenseService.class),googleTasks,
            new ActionPolicyCatalog(mapper),approvals,calendar,mock(GmailGateway.class),mock(ExpenseMetricsService.class),
            mock(GoogleFinanceSpreadsheetGateway.class),reminders,"America/Sao_Paulo",true,true,true);
        tools.configureIntentService(intents,true);
        var users=new HashMap<UUID,String>();
        when(store.claim(any(),any(),anyString())).thenAnswer(a->{
            UUID id=a.getArgument(0); users.put(id,a.getArgument(2));
            return new AssistantRequestStore.Claim(conversationId,turns.incrementAndGet(),Optional.empty());
        });
        doAnswer(a->{AssistantResult result=a.getArgument(0);
            history.add(Map.of("role","user","content",users.get(result.requestId())));
            history.add(Map.of("role","assistant","content",result.text()+"\nResultados reais: "+mapper.writeValueAsString(result.toolResults())));
            return null;
        }).when(store).finish(any());
        when(context.before(any(),anyLong())).thenAnswer(a->new ConversationContext.Window(omitHistory?List.of():List.copyOf(history),turns.get()-1,false));
        when(approvals.propose(any(),any(),anyLong(),anyString(),anyString())).thenAnswer(a->{
            proposals.add(a.getArgument(4));
            return new PendingAction(a.getArgument(0),a.getArgument(1),a.getArgument(2),a.getArgument(3),a.getArgument(4),"hash",
                PendingActionStatus.PENDING,Instant.now(),Instant.now().plusSeconds(900),null);
        });
        when(googleTasks.createTask(anyString(),anyString(),any())).thenAnswer(a->IntegrationResult.available(
            new GoogleTaskRecord(UUID.randomUUID().toString(),a.getArgument(0),a.getArgument(1),TaskStatus.PENDING,a.getArgument(2)),"Criada",false));
    }
    AssistantService assistant(LlmGateway gateway) throws Exception {
        var service=new AssistantService(gateway,tools,new AiProperties("openai","gpt-6.1-sol","low","",10,4096,120000,120),store,mapper,context);
        service.configureIntentService(intents); return service;
    }
    LlmGateway.ToolCall call(String id,String name,Object args) {return new LlmGateway.ToolCall(id,name,mapper.writeValueAsString(args));}
    Map<String,Object> reminder(String text,LocalDateTime time) {return Map.of("description",text,"dueAt",time.toString(),"timeZone","America/Sao_Paulo");}
    LlmGateway scripted(LlmGateway.ToolCall... calls) {
        var queue=new ArrayDeque<>(List.of(calls));
        return new LlmGateway() {
            public String provider(){return "test";} public String model(){return "test";}
            public Reply respond(String instructions,List<Map<String,Object>> input,List<Map<String,Object>> schemas) {
                if(queue.isEmpty()) return new Reply(List.of(),List.of(),"Concluído.",new Usage(10,10,0));
                var c=queue.remove(); return new Reply(List.of(Map.of("type","function_call","call_id",c.callId(),"name",c.name(),"arguments",c.arguments())),List.of(c),"",new Usage(10,10,0));
            }
        };
    }
    LocalDate tomorrow(){return LocalDate.now(ZoneId.of("America/Sao_Paulo")).plusDays(1);}
    @Test void reminderIsPersistedByRealBackend() {
        var reminder=new ReminderService(jdbc,mock(DeliveryService.class),"America/Sao_Paulo")
            .create(new CreateReminder(UUID.randomUUID(),"Teste",tomorrow().atTime(14,0),"America/Sao_Paulo"));
        assertThat(reminder.description()).isEqualTo("Teste");
    }
    @Test void twoDifferentRemindersAndDuplicateRetryPersistOnlyTwoRecords() throws Exception {
        var a=reminder("Levar carro",tomorrow().atTime(13,45)); var b=reminder("Ligar para Robson",tomorrow().atTime(16,0));
        var result=assistant(scripted(call("a","createReminder",a),call("b","createReminder",b),call("c","createReminder",a)))
            .respond(UUID.randomUUID(),conversationId,123,"Me avise das duas coisas");
        assertThat(jdbc.queryForObject("select count(*) from reminders",Integer.class)).as(result.status()+" "+result.text()+" "+result.toolResults()).isEqualTo(2);
        assertThat(result.text()).contains("Levar carro","Ligar para Robson");
        assertThat(result.status()).isEqualTo("COMPLETED");
    }
    @Test void partialFailurePreservesAndReportsEarlierSuccess() throws Exception {
        var result=assistant(scripted(call("a","createReminder",reminder("Válido",tomorrow().atTime(13,45))),
            call("b","createReminder",reminder("Passado",LocalDateTime.of(2020,1,1,0,0)))))
            .respond(UUID.randomUUID(),conversationId,123,"Dois lembretes");
        assertThat(jdbc.queryForObject("select count(*) from reminders",Integer.class)).as(result.status()+" "+result.text()+" "+result.toolResults()).isEqualTo(1);
        assertThat(result.toolResults()).extracting(ToolRegistry.Result::success).containsExactly(true,false);
        assertThat(result.text()).contains("Válido");
    }
    @Test void intentSurvivesMissingHistoryExpiresAndDoesNotCrossConversations() throws Exception {
        intents.remember(conversationId,UUID.randomUUID(),mapper.readTree("""
            {"objective":"Lavar carro","status":"WAITING","facts":[{"key":"horario","value":"14h"}],"missingFields":["dia"]}
            """));
        omitHistory=true;
        var observed=new ArrayList<String>();
        var gateway=mock(LlmGateway.class);
        when(gateway.provider()).thenReturn("test");when(gateway.model()).thenReturn("test");
        when(gateway.respond(anyString(),anyList(),anyList(),anyInt())).thenAnswer(a->{observed.add(a.getArgument(0));return new LlmGateway.Reply(List.of(),List.of(),"Qual dia?",new LlmGateway.Usage(1,1,0));});
        assistant(gateway).respond(UUID.randomUUID(),conversationId,123,"amanhã");
        assertThat(observed.getFirst()).contains("Lavar carro","14h");
        assertThat(intents.current(UUID.randomUUID())).isEmpty();
        jdbc.update("update conversation_intents set expires_at=?",java.sql.Timestamp.from(Instant.now().minusSeconds(1)));
        assertThat(intents.current(conversationId)).isEmpty(); intents.purgeExpired();
        assertThat(jdbc.queryForObject("select count(*) from conversation_intents",Integer.class)).isZero();
    }
    @Test void noDurationUsesThirtyMinuteDefaultAndKeepsCustomAdvanceInApproval() {
        var args=new LinkedHashMap<String,Object>();args.put("title","Lavar carro");args.put("description",null);
        args.put("startsAt",tomorrow()+"T14:00:00-03:00");args.put("endsAt",null);args.put("allDayDate",null);
        args.put("timeZone","America/Sao_Paulo");args.put("reminderMinutesBefore",15);
        var result=tools.execute(UUID.randomUUID(),call("a","createCalendarEvent",args),123,conversationId);
        assertThat(result.success()).isTrue();
        var saved=mapper.readTree(proposals.getFirst());
        assertThat(saved.path("endsAt").asString()).endsWith("14:30-03:00");
        assertThat(saved.path("reminderMinutesBefore").asInt()).isEqualTo(15);
        args.put("reminderMinutesBefore",-1);
        assertThat(tools.execute(UUID.randomUUID(),call("b","createCalendarEvent",args),123,conversationId).success()).isFalse();
        assertThat(proposals).hasSize(1);
    }
    @Test void priorityDefaultsToNormalAndDisabledDeliveryHidesReminderTool() {
        var args=new LinkedHashMap<String,Object>();args.put("businessId",null);args.put("description","Comprar tinta");
        args.put("priority",null);args.put("dueDate",null);args.put("notes",null);
        assertThat(tools.execute(UUID.randomUUID(),call("a","createTask",args),123,conversationId).success()).isTrue();
        verify(googleTasks).createTask(eq("Comprar tinta"),contains("MEDIUM"),isNull());
        tools.configureIntentService(intents,false);
        assertThat(tools.definitions(123)).noneMatch(t->"createReminder".equals(t.get("name")));
        assertThat(tools.execute(UUID.randomUUID(),call("b","createReminder",reminder("Carro",tomorrow().atTime(14,0))),123,conversationId).success()).isFalse();
    }
    @Test void currentIntentIncludesActualApprovalOutcome() {
        UUID source=UUID.randomUUID();
        intents.remember(conversationId,source,mapper.readTree("{\"objective\":\"Agenda\",\"status\":\"WAITING\",\"facts\":[],\"missingFields\":[\"aprovação\"]}"));
        jdbc.update("insert into pending_actions values (?,?,?,?,?)",source,"createCalendarEvent","EXECUTED",
            java.sql.Timestamp.from(Instant.now().plusSeconds(900)),java.sql.Timestamp.from(Instant.now()));
        var state=mapper.readTree(intents.current(conversationId).orElseThrow());
        assertThat(state.path("authoritativeApprovalOutcomes").get(0).path("status").asString()).isEqualTo("EXECUTED");
    }
    @Test void canonicalIdentityIgnoresJsonKeyOrdering() {
        assertThat(ToolCallIdentity.key(mapper,"createReminder","{\"b\":1.00,\"a\":2}"))
            .isEqualTo(ToolCallIdentity.key(mapper,"createReminder","{\"a\":2,\"b\":1}"));
    }

    // Opt-in live reasoning evaluation: real model, real registry, isolated H2 records; Google/Telegram are mocked.
    LlmGateway live() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("natural.language.live"));
        var env=new Properties();try(var reader=Files.newBufferedReader(Path.of(".env"))){env.load(reader);}
        String key=env.getProperty("OPENAI_API_KEY","");assertThat(key.isBlank()).isFalse();
        return new OpenAiLlmGateway(HttpClient.newHttpClient(),URI.create("https://api.openai.com/v1/responses"),
            new AiProperties("openai","gpt-6.1-sol","low",key,10,4096,120000,120),mapper);
    }
    @Test void liveScreenshotRequestDoesNotRequireDuration() throws Exception {
        var result=assistant(live()).respond(UUID.randomUUID(),conversationId,123,
            "Agenda que eu tenho que lavar o carro amanhã às 14h, me avisa com 15 minutos de antecedência");
        assertReminder(tomorrow().atTime(13,45));assertThat(result.status()).isEqualTo("COMPLETED");
    }
    @Test void liveOneMinuteReminder() throws Exception {
        var service=assistant(live());Instant before=Instant.now();
        var result=service.respond(UUID.randomUUID(),conversationId,123,"Me lembre de beber água daqui a um minuto.");
        assertThat(result.status()).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("select count(*) from reminders",Integer.class)).isEqualTo(1);
        Instant due=jdbc.queryForObject("select due_at from reminders",OffsetDateTime.class).toInstant();
        assertThat(due).isBetween(before.plusSeconds(50),Instant.now().plusSeconds(70));
    }
    @Test void liveFollowupUsesIntentEvenWhenHistoryIsUnavailable() throws Exception {
        var service=assistant(live());
        service.respond(UUID.randomUUID(),conversationId,123,"Não deixa eu esquecer de levar o carro para lavar amanhã. Ainda vou te dizer o horário.");
        assertThat(jdbc.queryForObject("select count(*) from reminders",Integer.class)).isZero();
        assertThat(intents.current(conversationId)).isPresent();omitHistory=true;
        service.respond(UUID.randomUUID(),conversationId,123,"Às 14h, mas me dá um toque 15 minutos antes.");
        assertReminder(tomorrow().atTime(13,45));
    }
    @Test void liveClarificationFromClientScreenshotChangesEventIntoReminder() throws Exception {
        var gateway=live();
        history.add(Map.of("role","user","content","Agenda que eu tenho que lavar o carro amanhã às 14h, me avisa com 15 minutos de antecedência"));
        history.add(Map.of("role","assistant","content","Qual será a duração?"));
        assistant(gateway).respond(UUID.randomUUID(),conversationId,123,"Duração indiferente, só quero que me lembre");
        assertReminder(tomorrow().atTime(13,45));assertThat(proposals).isEmpty();
    }
    @Test void liveImplicitRelativeAndCompoundRequests() throws Exception {
        var service=assistant(live());Instant before=Instant.now();
        var result=service.respond(UUID.randomUUID(),conversationId,123,
            "Não deixa eu esquecer de beber água daqui a 2 minutos e me dá um toque para ligar pro Robson daqui a 3 minutos.");
        assertThat(jdbc.queryForObject("select count(*) from reminders",Integer.class)).isEqualTo(2);
        var due=jdbc.queryForList("select due_at from reminders order by due_at",java.time.OffsetDateTime.class);
        assertThat(due.getFirst().toInstant()).isBetween(before.plusSeconds(90),Instant.now().plusSeconds(150));
        assertThat(result.text()).containsIgnoringCase("água").containsIgnoringCase("Robson");
    }
    @Test void liveCalendarProposalContainsCustomAdvanceAndDefaultDuration() throws Exception {
        assistant(live()).respond(UUID.randomUUID(),conversationId,123,
            "Crie um compromisso no Google Agenda amanhã às 14h, Lavar carro. Pode usar a duração padrão e me avise no Telegram 15 minutos antes.");
        assertThat(proposals).hasSize(1);
        var saved=mapper.readTree(proposals.getFirst());
        assertThat(OffsetDateTime.parse(saved.path("endsAt").asString()).toInstant())
            .isEqualTo(tomorrow().atTime(14,30).atZone(ZoneId.of("America/Sao_Paulo")).toInstant());
        assertThat(saved.path("reminderMinutesBefore").asInt()).isEqualTo(15);
        assertThat(jdbc.queryForObject("select count(*) from reminders",Integer.class)).isZero();
    }
    void assertReminder(LocalDateTime due) {
        assertThat(jdbc.queryForObject("select count(*) from reminders",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select due_at_local from reminders",java.sql.Timestamp.class).toLocalDateTime()).isEqualTo(due);
    }
}
