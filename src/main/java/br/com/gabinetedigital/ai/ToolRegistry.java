package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.approval.ApprovalService;
import br.com.gabinetedigital.business.*;
import br.com.gabinetedigital.expense.*;
import br.com.gabinetedigital.finance.ExpenseMetricsService;
import br.com.gabinetedigital.finance.ExpenseQueryFilter;
import br.com.gabinetedigital.finance.ExpenseSearchService;
import br.com.gabinetedigital.finance.GoogleFinanceSpreadsheetGateway;
import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.calendar.CalendarGateway;
import br.com.gabinetedigital.integration.calendar.CalendarQuery;
import br.com.gabinetedigital.integration.calendar.CreateCalendarEventCommand;
import br.com.gabinetedigital.integration.gmail.GmailGateway;
import br.com.gabinetedigital.integration.gmail.GmailQuery;
import br.com.gabinetedigital.integration.tasks.GoogleTaskRecord;
import br.com.gabinetedigital.integration.tasks.GoogleTasksGateway;
import br.com.gabinetedigital.reminder.CreateReminder;
import br.com.gabinetedigital.reminder.ReminderService;
import br.com.gabinetedigital.task.*;
import jakarta.validation.Validator;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.*;

@Component
public class ToolRegistry {
    private static final ZoneId FINANCE_TIME_ZONE = ZoneId.of("America/Sao_Paulo");
    private static final Set<String> SPREADSHEET_TOOLS = Set.of("createFinancialSpreadsheet", "writeFinancialSheet",
        "readFinancialSpreadsheet", "editFinancialSpreadsheet");
    public record Result(String name, boolean success, String message, Object data) {}
    public record CategoryProblem(String reason) {}
    public record CategoryConfirmation(String question) {}
    record CreateCategoryQuery(@NotBlank @Size(max=80) String name) {}
    private ExpenseCategoryConfirmationService categoryConfirmations;

    @org.springframework.beans.factory.annotation.Autowired
    public void configureCategoryConfirmations(ExpenseCategoryConfirmationService confirmations) {
        this.categoryConfirmations = confirmations;
    }
    record ExpenseSearchQuery(@Size(max=10) String fromDate, @Size(max=10) String throughDate,
                              @Size(max=36) String businessId, @Size(max=80) String category,
                              @Size(max=100) String description,
                              @Pattern(regexp="SYNCED|NOT_SYNCED") String syncStatus,
                              @Size(max=36) String expenseId, @Size(max=512) String cursor,
                              @Min(1) @Max(50) Integer limit) {}
    record CreateBusinessQuery(@NotBlank @Size(max=120) String name, @NotNull FinancialContext financialContext) {}
    record TaskQuery(@NotNull TaskStatus status) {}
    record CreateReminderQuery(@NotBlank @Size(max=500) String description,
                               @NotBlank @Size(max=40) String dueAt,
                               @Size(max=100) String timeZone) {}
    record CreateGoogleTaskQuery(UUID businessId, @NotBlank @Size(max=500) String description,
                                 Priority priority, String dueDate,
                                 @Size(max=5000) String notes) {}
    record CompleteTaskQuery(@NotBlank @Size(max=200) String taskId) {}
    record ExpenseMetricsQuery(@Size(max=10) String fromDate,
                               @Size(max=10) String throughDate,
                               @Size(max=36) String businessId,
                               @Size(max=80) String category,
                               @Size(max=100) String description) {}
    record UpdateExpenseQuery(@NotBlank @Size(max=36) String expenseId,
                              @DecimalMin("0.01") @Digits(integer=17,fraction=2) java.math.BigDecimal amount,
                              @Size(max=10) String occurredOn,@Size(max=80) String category,
                              @Size(max=500) String description,@Size(max=120) String payer,
                              @Size(max=36) String businessId,Boolean clearBusiness) {}
    record DeleteExpenseQuery(@NotBlank @Size(max=36) String expenseId) {}
    record WriteFinancialSheetQuery(@NotNull @Size(min=1,max=20) List<@NotBlank @Size(max=36) String> expenseIds) {}
    record ResolveBusinessQuery(@NotBlank @Size(max=120) String reference,FinancialContext financialContext) {}
    record CalendarEventsQuery(@NotBlank @Size(max=40) String startsAt,
                               @NotBlank @Size(max=40) String endsAt,
                               @NotBlank @Size(max=100) String timeZone) {}
    record GmailMessagesQuery(@NotBlank @Size(max=40) String receivedAtOrAfter,
                              @NotBlank @Size(max=40) String receivedBefore,
                              @Min(1) @Max(20) int maxResults) {}
    record SpreadsheetReadQuery(@NotBlank String operation, String tab, String range,
                                String cursor,@Min(1) @Max(3) Integer limit,@Min(0) @Max(2) Integer sampleRows) {}
    record CategoryQuery(String cursor,@Min(1) @Max(50) Integer limit) {}
    record SpreadsheetEditQuery(@NotBlank String operation, String tab, String title, String range,
                                List<String> headers,
                                List<GoogleFinanceSpreadsheetGateway.SpreadsheetCell> cells, String format) {}
    record CalendarEventInput(@NotBlank @Size(max=200) String title,
                              @Size(max=1000) String description,
                              String startsAt,
                              String endsAt,
                              String allDayDate,
                              String timeZone,
                              @Min(0) @Max(10080) Integer reminderMinutesBefore) {}
    private final ObjectMapper mapper;
    private final Validator validator;
    private final BusinessService businesses;
    private final ExpenseRepository expenses;
    private final ExpenseService expenseService;
    private final ExpenseMetricsService expenseMetrics;
    private final GoogleTasksGateway googleTasks;
    private final CalendarGateway calendar;
    private final GmailGateway gmail;
    private final GoogleFinanceSpreadsheetGateway financeSpreadsheets;
    private final ReminderService reminders;
    private final ApprovalService approvals;
    private final ActionPolicyCatalog policies;
    private final List<Map<String,Object>> definitions;
    private final Map<String,Set<String>> fields = new LinkedHashMap<>();
    private final ZoneId defaultTimeZone;
    private java.time.Clock clock=java.time.Clock.systemUTC();
    private final boolean reminderToolsEnabled;
    private final boolean spreadsheetsEnabled;
    private final boolean googleTasksEnabled;
    private br.com.gabinetedigital.conversation.ConversationIntentService intents;
    private boolean notificationDeliveryEnabled=true;
    @org.springframework.beans.factory.annotation.Autowired
    public void configureClock(java.time.Clock clock) { this.clock=Objects.requireNonNull(clock); }
    private br.com.gabinetedigital.activity.ScheduledActivityService activities;
    private boolean calendarActivitiesEnabled;
    private ExpenseCategoryService categoryCatalog;
    private ExpenseSearchService expenseSearch;
    private ExpenseMutationService expenseMutations;
    private br.com.gabinetedigital.finance.FinanceSpreadsheetSchemaService spreadsheetSchema;
    @org.springframework.beans.factory.annotation.Autowired
    public void configureFinanceCatalog(ExpenseCategoryService categories,
            br.com.gabinetedigital.finance.FinanceSpreadsheetSchemaService schema) {
        this.categoryCatalog=categories;this.spreadsheetSchema=schema;
    }
    @org.springframework.beans.factory.annotation.Autowired
    public void configureExpenseSearch(ExpenseSearchService search) { this.expenseSearch=search; }
    @org.springframework.beans.factory.annotation.Autowired
    public void configureExpenseMutations(ExpenseMutationService mutations) { this.expenseMutations=mutations; }
    @org.springframework.beans.factory.annotation.Autowired
    public void configureActivities(br.com.gabinetedigital.activity.ScheduledActivityService activities,
            @org.springframework.beans.factory.annotation.Value("${app.calendar-activities.enabled:false}") boolean enabled) {
        this.activities=activities;this.calendarActivitiesEnabled=enabled;
        org.slf4j.LoggerFactory.getLogger(ToolRegistry.class).info("Calendar activities enabled={}",enabled);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void configureIntentService(br.com.gabinetedigital.conversation.ConversationIntentService intents,
            @org.springframework.beans.factory.annotation.Value("${app.telegram.notifications-enabled:false}") boolean deliveryEnabled) {
        this.intents=intents; this.notificationDeliveryEnabled=deliveryEnabled;
        org.slf4j.LoggerFactory.getLogger(ToolRegistry.class).info(
            "Assistant capabilities: legacyReminders={}, notifications={}, googleTasks={}, spreadsheets={}",
            reminderToolsEnabled && deliveryEnabled,deliveryEnabled,googleTasksEnabled,spreadsheetsEnabled);
    }

    @SuppressWarnings("unchecked")
    @org.springframework.beans.factory.annotation.Autowired
    public ToolRegistry(ObjectMapper mapper, Validator validator, BusinessService businesses,
                        ExpenseRepository expenses, ExpenseService expenseService,
                        GoogleTasksGateway googleTasks, ActionPolicyCatalog policies,
                        ApprovalService approvals, CalendarGateway calendar, GmailGateway gmail,
                        ExpenseMetricsService expenseMetrics, GoogleFinanceSpreadsheetGateway financeSpreadsheets,
                        ReminderService reminders,
                        @org.springframework.beans.factory.annotation.Value("${app.reminders.time-zone:America/Sao_Paulo}") String defaultTimeZone,
                        @org.springframework.beans.factory.annotation.Value("${app.reminders.ai-tools-enabled:false}") boolean reminderToolsEnabled,
                        @org.springframework.beans.factory.annotation.Value("${app.google.spreadsheets.enabled:false}") boolean spreadsheetsEnabled,
                        @org.springframework.beans.factory.annotation.Value("${app.google.tasks.enabled:false}") boolean googleTasksEnabled) throws Exception {
        this.mapper=mapper; this.validator=validator; this.businesses=businesses;
        this.expenses=expenses; this.expenseService=expenseService; this.googleTasks=googleTasks;
        this.policies=policies; this.approvals=approvals;
        this.calendar=calendar; this.gmail=gmail; this.defaultTimeZone=ZoneId.of(defaultTimeZone);
        this.financeSpreadsheets=financeSpreadsheets;
        this.reminders=reminders;
        this.reminderToolsEnabled=reminderToolsEnabled;
        this.expenseMetrics=expenseMetrics; this.spreadsheetsEnabled=spreadsheetsEnabled;
        this.googleTasksEnabled=googleTasksEnabled;
        var resource=new ClassPathResource("ai/tools-v1.json");
        var root=mapper.readTree(resource.getContentAsString(StandardCharsets.UTF_8));
        var definitions=new ArrayList<Map<String,Object>>();
        var toolNames=new LinkedHashSet<String>();
        for (var node:root) {
            var name=node.path("name").asString();
            if (name.isBlank() || !toolNames.add(name))
                throw new IllegalStateException("Nome de ferramenta ausente ou duplicado.");
            definitions.add(mapper.convertValue(node,Map.class));
            var names=new HashSet<String>();
            for (var key:node.path("parameters").path("required")) names.add(key.asString());
            fields.put(name,Set.copyOf(names));
        }
        policies.validateToolNames(toolNames);
        this.definitions=List.copyOf(definitions);
    }
    /** Compatibility constructor for tests and direct construction without reminder delivery wiring. */
    public ToolRegistry(ObjectMapper mapper, Validator validator, BusinessService businesses,
                        ExpenseRepository expenses, ExpenseService expenseService,
                        GoogleTasksGateway googleTasks, ActionPolicyCatalog policies,
                        ApprovalService approvals, CalendarGateway calendar, GmailGateway gmail,
                        ExpenseMetricsService expenseMetrics, String defaultTimeZone,
                        boolean spreadsheetsEnabled, boolean googleTasksEnabled) throws Exception {
        this(mapper, validator, businesses, expenses, expenseService, googleTasks, policies, approvals,
            calendar, gmail, expenseMetrics, null, null, defaultTimeZone, false, spreadsheetsEnabled, googleTasksEnabled);
    }
    /** Direct API calls have no verified Telegram identity and therefore receive no approval tools. */
    @org.springframework.beans.factory.annotation.Value("${PROJURIS_DEV_ENABLED:false}")
    private boolean projurisDevEnabled;

    @org.springframework.beans.factory.annotation.Value("${TELEGRAM_ALLOWED_USER_ID:0}")
    private String projurisAllowedUser;

    private boolean canReadProjuris(long userId) {
        return projurisDevEnabled && userId > 0 && Long.toString(userId).equals(projurisAllowedUser);
    }

    public List<Map<String,Object>> definitions() { return definitions(0); }
    public List<Map<String,Object>> definitions(long userId) {
        return definitions.stream()
            .filter(d -> !List.of("listProjurisTasks", "getProjurisTask").contains(d.get("name")) || canReadProjuris(userId))
            .filter(d -> !calendarActivitiesEnabled || !Set.of("listTasks","completeTask","createReminder","createCalendarEvent").contains(d.get("name")))
            .filter(d -> calendarActivitiesEnabled && activities!=null && userId>0 || !Set.of("scheduleActivity","listActivities","updateActivityNotice","rescheduleActivity").contains(d.get("name")))
            .filter(definition -> spreadsheetsEnabled || !SPREADSHEET_TOOLS.contains(definition.get("name")))
            .filter(definition -> userId > 0 || !SPREADSHEET_TOOLS.contains(definition.get("name")))
            .filter(definition -> userId > 0 || !Set.of("createBusiness","createExpenseCategory").contains(definition.get("name")))
            .filter(definition -> !calendarActivitiesEnabled || userId > 0 || !"createTask".equals(definition.get("name")))
            .filter(definition -> googleTasksEnabled || !Set.of("createTask", "listTasks", "completeTask")
                .contains(definition.get("name")))
            .filter(definition -> reminderToolsEnabled && notificationDeliveryEnabled || !"createReminder".equals(definition.get("name")))
            .filter(definition -> intents!=null && userId>0 || !"rememberIntent".equals(definition.get("name")))
            .filter(definition -> userId > 0 || !"createReminder".equals(definition.get("name")))
            .filter(definition -> userId > 0 || policies.require((String)definition.get("name")).autonomy()
                != ActionAutonomy.REQUIRES_APPROVAL)
            .toList();
    }
    public boolean isWrite(String name) {
        return !"rememberIntent".equals(name) && policies.find(name).map(policy -> policy.autonomy()!=ActionAutonomy.READ_ONLY).orElse(false);
    }
    public ActionAutonomy autonomy(String name) { return policies.require(name).autonomy(); }

    public Result execute(UUID requestId, LlmGateway.ToolCall call) {
        return execute(requestId, call, 0);
    }

    public Result execute(UUID requestId, LlmGateway.ToolCall call, long userId) {
        return execute(requestId,call,userId,null);
    }

    public Result execute(UUID requestId, LlmGateway.ToolCall call, long userId, UUID conversationId) {
        if (!fields.containsKey(call.name())) return failure(call.name(),"Ferramenta nao permitida.");
        if(calendarActivitiesEnabled && Set.of("listTasks","completeTask","createReminder","createCalendarEvent").contains(call.name()))
            return failure(call.name(),"As atividades são registradas pela agenda unificada. Use scheduleActivity ou listActivities.");
        if(Set.of("scheduleActivity","listActivities","updateActivityNotice","rescheduleActivity").contains(call.name()) && (!calendarActivitiesEnabled || activities==null || userId<=0))
            return failure(call.name(),"Agendamento unificado indisponível para esta solicitação.");
        if (calendarActivitiesEnabled && "createTask".equals(call.name()) && userId <= 0)
            return failure(call.name(),"Só o usuário Telegram autorizado pode criar tarefas.");
        if (!googleTasksEnabled && Set.of("createTask", "listTasks", "completeTask").contains(call.name()))
            return failure(call.name(),"O Google Tasks ainda não foi habilitado para este serviço.");
        if (!spreadsheetsEnabled && SPREADSHEET_TOOLS.contains(call.name()))
            return failure(call.name(),"A integração financeira com planilhas ainda está desligada.");
        if (SPREADSHEET_TOOLS.contains(call.name()) && userId <= 0)
            return failure(call.name(),"Só o usuário Telegram autorizado pode acessar a planilha financeira.");
        if ("createExpenseCategory".equals(call.name()) && (userId <= 0 || categoryCatalog == null))
            return failure(call.name(),"Só o usuário Telegram autorizado pode criar categorias.");
        if ("createBusiness".equals(call.name()) && userId <= 0)
            return failure(call.name(),"Só o usuário Telegram autorizado pode cadastrar negócios.");
        if ("createReminder".equals(call.name()) && (!reminderToolsEnabled || !notificationDeliveryEnabled))
            return failure(call.name(),"A criação de lembretes pelo bot está temporariamente desabilitada.");
        if ("createReminder".equals(call.name()) && userId <= 0)
            return failure(call.name(),"Só o usuário Telegram autorizado pode agendar lembretes.");
        var policy=policies.require(call.name());
        try {
            if (call.arguments().length()>12000) return failure(call.name(),"Argumentos excedem o limite.");
            JsonNode args=mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(call.arguments());
            if (!args.isObject()) return failure(call.name(),"Argumentos devem ser um objeto JSON.");
            if("createCalendarEvent".equals(call.name()) && !args.has("reminderMinutesBefore"))
                ((tools.jackson.databind.node.ObjectNode)args).putNull("reminderMinutesBefore");
            if("readFinancialSpreadsheet".equals(call.name()))
                for(String field:List.of("cursor","limit","sampleRows"))
                    if(!args.has(field))((tools.jackson.databind.node.ObjectNode)args).putNull(field);
            if ("listProjurisTasks".equals(call.name())) {
                var object = (tools.jackson.databind.node.ObjectNode) args;
                if (!object.has("client")) object.putNull("client");
                if (!object.has("dateField")) object.putNull("dateField");
            }
            var actual=new HashSet<String>(); args.propertyNames().forEach(actual::add);
            if (!actual.equals(fields.get(call.name())))
                return failure(call.name(),"Campos ausentes ou nao permitidos. Solicite os dados necessarios.");
            if ("getProjurisTask".equals(call.name())) {
                if (!canReadProjuris(userId)) return failure(call.name(), "Consulta Projuris indisponível.");
                var query = new br.com.gabinetedigital.telegram.ProjurisDevQuery(
                    "todas", null, 1, 10, args.path("taskId").asString(null), false);
                String report = query.run(mapper, true);
                return new Result(call.name(), report.startsWith("📋"), report, null);
            }
            if ("listProjurisTasks".equals(call.name())) {
                if (!canReadProjuris(userId)) return failure(call.name(), "Consulta Projuris indisponível.");
                var query = new br.com.gabinetedigital.telegram.ProjurisDevQuery(
                    args.path("filter").asString("todas"), args.path("deadline").asString(null),
                    args.path("page").asInt(1), args.path("pageSize").asInt(5), null,
                    !"detalhado".equals(args.path("view").asString("")));
                String report = query.run(mapper, false, "contagem".equals(args.path("view").asString("")),
                    args.path("client").asString(null), "prevista".equals(args.path("dateField").asString("")));
                return new Result(call.name(), report.startsWith("📋"), report, null);
            }
            if ("rememberIntent".equals(call.name())) {
                if(intents==null || userId<=0 || conversationId==null) return failure(call.name(),"Contexto de conversa indisponível.");
                return new Result(call.name(),true,"Contexto operacional atualizado.",intents.remember(conversationId,requestId,args));
            }
            if("scheduleActivity".equals(call.name())) {
                var input=mapper.treeToValue(args,br.com.gabinetedigital.activity.CreateActivity.class);
                if(Boolean.TRUE.equals(input.notifyEnabled()) && !notificationDeliveryEnabled)
                    return failure(call.name(),"O envio de avisos está desabilitado. Você pode escolher só registrar, sem aviso.");
                var saved=activities.create(requestId,input);
                return new Result(call.name(),saved.status().equals("ACTIVE"),saved.status().equals("ACTIVE")
                    ? "Atividade registrada no Google Agenda." : "Atividade aguardando confirmação da Agenda; o sistema tentará sincronizar novamente.",saved);
            }
            if ("rescheduleActivity".equals(call.name())) {
                var saved = activities.reschedule(UUID.fromString(args.path("activityId").asString()),
                    args.path("startsAt").asString(), args.path("endsAt").asString(null));
                return new Result(call.name(), true, "Horário da atividade atualizado; antecedência dos avisos preservada.", saved);
            }
            if ("updateActivityNotice".equals(call.name())) {
                if (!notificationDeliveryEnabled)
                    return failure(call.name(), "O envio de avisos no Telegram está desabilitado.");
                if (!args.path("minutesBefore").isIntegralNumber())
                    return failure(call.name(), "Informe a antecedência em minutos inteiros.");
                var saved = activities.updateNotice(UUID.fromString(args.path("activityId").asString()),
                    Integer.parseInt(args.path("minutesBefore").asString()));
                return new Result(call.name(), true, "Aviso atualizado na Agenda e no Telegram.", saved);
            }
            if("listActivities".equals(call.name()))
                return new Result(call.name(),true,"Atividades consultadas.",activities.list(args.path("status").isNull()?null:args.path("status").asString()));
            if (policy.autonomy()==ActionAutonomy.REQUIRES_APPROVAL) {
                if (userId <= 0) return failure(call.name(),"Esta acao exige confirmação do usuario Telegram autorizado.");
                if (call.callId()==null || call.callId().isBlank())
                    return failure(call.name(),"Identificador da proposta invalido.");
                UUID actionId=UUID.nameUUIDFromBytes((requestId+":"+ToolCallIdentity.key(mapper,call.name(),call.arguments())).getBytes(StandardCharsets.UTF_8));
                String parameters;
                br.com.gabinetedigital.finance.GoogleFinanceSpreadsheetGateway.SpreadsheetEditPrecondition editPrecondition = null;
                if ("completeTask".equals(call.name())) {
                    var query=validated(args,CompleteTaskQuery.class);
                    IntegrationResult<GoogleTaskRecord> lookup=googleTasks.getTask(query.taskId());
                    if (lookup.status()!=br.com.gabinetedigital.integration.IntegrationStatus.AVAILABLE)
                        return failure(call.name(),lookup.message());
                    GoogleTaskRecord task=lookup.value();
                    if (task.status()!=TaskStatus.PENDING)
                        return failure(call.name(),"A tarefa nao esta pendente e nao foi proposta para conclusao.");
                    parameters=mapper.writeValueAsString(Map.of("taskId",task.id(),"taskTitle",task.title()));
                } else if ("createCalendarEvent".equals(call.name())) {
                    CalendarEventInput input=normalizeCalendarEvent(validated(args,CalendarEventInput.class));
                    parameters=mapper.writeValueAsString(input);
                } else if ("writeFinancialSheet".equals(call.name())) {
                    if (!spreadsheetsEnabled) return failure(call.name(),"A integração financeira com planilhas ainda está desligada.");
                    var query=validated(args,WriteFinancialSheetQuery.class);
                    List<UUID> ids=query.expenseIds().stream().map(UUID::fromString).distinct().toList();
                    if (ids.size()!=query.expenseIds().size())
                        return failure(call.name(),"O mesmo lançamento foi informado mais de uma vez.");
                    if (expenses.findAllById(ids).size()!=ids.size())
                        return failure(call.name(),"Uma ou mais despesas não foram encontradas; nada foi enviado.");
                    parameters=mapper.writeValueAsString(Map.of("expenseIds",ids.stream().map(UUID::toString).toList()));
                } else if ("editFinancialSpreadsheet".equals(call.name())) {
                    SpreadsheetEditQuery query=validatedSpreadsheetEdit(args);
                    parameters=serializeSpreadsheetEdit(query);
                    editPrecondition = financeSpreadsheets.prepareSpreadsheetEdit(new GoogleFinanceSpreadsheetGateway.SpreadsheetEdit(
                        query.operation(),query.tab(),query.title(),query.range(),query.headers(),query.cells(),query.format()));
                } else if ("updateExpense".equals(call.name())) {
                    var query=validated(withNullableDefaults(args,"amount","occurredOn","category","description","payer","businessId"),UpdateExpenseQuery.class);
                    boolean clearBusiness=Boolean.TRUE.equals(query.clearBusiness());
                    var proposal=expenseMutations.prepareUpdate(UUID.fromString(query.expenseId()),new ExpenseMutationService.UpdateInput(
                        query.amount(),query.occurredOn()==null||query.occurredOn().isBlank()?null:LocalDate.parse(query.occurredOn()),
                        query.category(),query.description(),query.payer(),parseOptionalUuid(query.businessId()),clearBusiness));
                    parameters=proposal.parametersJson();
                } else if ("deleteExpense".equals(call.name())) {
                    var query=validated(args,DeleteExpenseQuery.class);
                    parameters=expenseMutations.prepareDelete(UUID.fromString(query.expenseId())).parametersJson();
                } else {
                    return failure(call.name(),"Esta ação ainda não possui executor disponível.");
                }
                var pending=editPrecondition==null
                    ? approvals.propose(actionId,requestId,userId,call.name(),parameters)
                    : approvals.propose(actionId,requestId,userId,call.name(),parameters,editPrecondition);
                return new Result(call.name(),true,"Aguardando sua confirmacao no Telegram.",
                    Map.of("pendingActionId",pending.id().toString(),"expiresAt",pending.expiresAt().toString()));
            }
            // A stable ID is assigned by the backend, never supplied by the model.
            var operationId=UUID.nameUUIDFromBytes((requestId+":"+ToolCallIdentity.key(mapper,call.name(),call.arguments())).getBytes(StandardCharsets.UTF_8));
            if ("createBusiness".equals(call.name())) {
                CreateBusinessQuery query=validated(args,CreateBusinessQuery.class);
                BusinessResolution existing=businesses.resolve(query.name(),null);
                if (existing.status()==BusinessResolution.Status.RESOLVED)
                    return new Result(call.name(),false,"Esse negócio já está cadastrado: "
                        + existing.candidates().getFirst().name() + ".",existing);
                if (existing.status()==BusinessResolution.Status.AMBIGUOUS)
                    return new Result(call.name(),false,existing.explanation(),existing);
                var created=businesses.create(new br.com.gabinetedigital.business.CreateBusiness(
                    operationId,query.name().strip(),query.financialContext()));
                return new Result(call.name(),true,"Negócio cadastrado.",created);
            }
            Object result=switch(call.name()) {
                case "createExpenseCategory" ->
                    categoryCatalog.createOrResolve(validated(args, CreateCategoryQuery.class).name());
                case "registerExpense" -> {
                    var object=(tools.jackson.databind.node.ObjectNode)args.deepCopy();
                    object.put("requestId",operationId.toString());
                    if(!object.hasNonNull("occurredOn")||object.path("occurredOn").asString("").isBlank())
                        object.put("occurredOn",LocalDate.now(clock.withZone(FINANCE_TIME_ZONE)).toString());
                    if (userId > 0) {
                        if (object.path("description").isNull()) object.put("description", object.path("category").asString(""));
                        if (object.path("payer").isNull()) object.put("payer", "Você");
                    }
                    var dto=validated(object,CreateExpense.class);
                    try {
                        yield expenseService.create(dto);
                    } catch (CategoryResolutionException ex) {
                        if (ex.reason() != CategoryResolutionException.Reason.UNKNOWN || categoryConfirmations == null
                            || conversationId == null || userId <= 0 || isCategoryId(dto.category())) throw ex;
                        categoryConfirmations.propose(conversationId, userId, dto);
                        String question = "Quer criar a categoria " + dto.category().strip()
                            + " e registrar essa despesa nela?";
                        yield new CategoryConfirmation(question);
                    }
                }
                case "createTask" -> {
                    CreateGoogleTaskQuery query=validated(args,CreateGoogleTaskQuery.class);
                    String notes=taskNotes(query);
                    LocalDate dueDate=query.dueDate()==null || query.dueDate().isBlank()
                        ? null : LocalDate.parse(query.dueDate());
                    yield googleTasks.createTask(query.description().strip(),notes,dueDate);
                }
                case "createReminder" -> {
                    var query=validated(args,CreateReminderQuery.class);
                    yield reminders.create(new CreateReminder(operationId, query.description().strip(),
                        LocalDateTime.parse(query.dueAt()), query.timeZone()));
                }
                case "createFinancialSpreadsheet" -> financeSpreadsheets.createFinancialSpreadsheet();
                case "readFinancialSpreadsheet" -> readFinancialSpreadsheet(validated(args, SpreadsheetReadQuery.class));
                case "listExpenseCategories" -> {
                    var query=validated(args,CategoryQuery.class);
                    yield categoryCatalog.listActive(query.cursor(),query.limit());
                }
                case "listBusinesses" -> businesses.list(0);
                case "resolveBusiness" -> {
                    var query=validated(args,ResolveBusinessQuery.class);
                    yield businesses.resolve(query.reference(),query.financialContext());
                }
                case "listTasks" -> googleTasks.listTasks(validated(args,TaskQuery.class).status(),50);
                case "listExpenses" -> {
                    var query=validated(withNullableDefaults(args,"fromDate","throughDate","category","description",
                        "syncStatus","expenseId","cursor","limit"),ExpenseSearchQuery.class);
                    if(expenseSearch==null) {
                        UUID businessId=parseOptionalUuid(query.businessId());
                        PageRequest page=PageRequest.of(0,50,Sort.by("occurredOn").descending().and(Sort.by("id")));
                        yield businessId==null ? expenses.findAll(page).getContent()
                            : expenses.findByBusinessId(businessId,page).getContent();
                    }
                    UUID businessId=parseOptionalUuid(query.businessId());
                    UUID categoryId=null;
                    String categoryName=null;
                    if(query.category()!=null&&!query.category().isBlank()) {
                        var category=categoryCatalog.resolveForFilter(query.category());
                        categoryId=category.id();categoryName=category.name();
                    }
                    LocalDate from=query.fromDate()==null||query.fromDate().isBlank()?null:LocalDate.parse(query.fromDate());
                    LocalDate through=query.throughDate()==null||query.throughDate().isBlank()?null:LocalDate.parse(query.throughDate());
                    ExpenseQueryFilter.SyncStatus syncStatus=query.syncStatus()==null?null
                        :ExpenseQueryFilter.SyncStatus.valueOf(query.syncStatus());
                    var filter=new ExpenseQueryFilter(from,through,businessId,categoryId,query.description(),syncStatus,
                        parseOptionalUuid(query.expenseId()));
                    yield expenseSearch.find(filter,query.cursor(),query.limit());
                }
                case "getExpenseMetrics" -> {
                    ExpenseMetricsQuery query=validated(withNullableDefaults(args,"category","description"),ExpenseMetricsQuery.class);
                    LocalDate from=query.fromDate()==null ? null : LocalDate.parse(query.fromDate());
                    LocalDate through=query.throughDate()==null ? null : LocalDate.parse(query.throughDate());
                    UUID businessId=parseOptionalUuid(query.businessId());
                    UUID categoryId=null;
                    String categoryName=null;
                    if(query.category()!=null&&!query.category().isBlank()) {
                        var category=categoryCatalog.resolveForFilter(query.category());
                        categoryId=category.id();categoryName=category.name();
                    }
                    yield expenseMetrics.summarize(from,through,businessId,categoryId,categoryName,query.description());
                }
                case "getCalendarEvents" -> {
                    CalendarEventsQuery query=validated(args,CalendarEventsQuery.class);
                    Instant startsAt=OffsetDateTime.parse(query.startsAt()).toInstant();
                    Instant endsAt=OffsetDateTime.parse(query.endsAt()).toInstant();
                    if (!endsAt.isAfter(startsAt) || Duration.between(startsAt,endsAt).compareTo(Duration.ofDays(31))>0)
                        throw new IllegalArgumentException("Janela de calendário inválida.");
                    yield calendar.listEvents(new CalendarQuery(startsAt,endsAt,ZoneId.of(query.timeZone()),List.of()));
                }
                case "searchRecentEmails" -> {
                    GmailMessagesQuery query=validated(args,GmailMessagesQuery.class);
                    Instant startsAt=OffsetDateTime.parse(query.receivedAtOrAfter()).toInstant();
                    Instant endsAt=OffsetDateTime.parse(query.receivedBefore()).toInstant();
                    if (!endsAt.isAfter(startsAt) || Duration.between(startsAt,endsAt).compareTo(Duration.ofDays(7))>0)
                        throw new IllegalArgumentException("Janela de e-mail inválida.");
                    yield gmail.listRecentMessages(new GmailQuery(startsAt,endsAt,query.maxResults()));
                }
                default -> throw new IllegalArgumentException("Ferramenta nao permitida.");
            };
            if (result instanceof CategoryConfirmation confirmation)
                return new Result(call.name(), false, confirmation.question(), confirmation);
            if(result instanceof IntegrationResult<?> integration) {
                if(integration.status()==br.com.gabinetedigital.integration.IntegrationStatus.AVAILABLE)
                    return new Result(call.name(),true,integration.message(),integration.value());
                return failure(call.name(),integration.message());
            }
            if(result instanceof BusinessResolution resolution)
                return new Result(call.name(),resolution.status()==BusinessResolution.Status.RESOLVED,resolution.explanation(),resolution);
            if("createFinancialSpreadsheet".equals(call.name()))
                return new Result(call.name(),true,"Planilha financeira disponível.",result);
            if("readFinancialSpreadsheet".equals(call.name()))
                return new Result(call.name(),true,"Consulta concluída.",result);
            if("listExpenseCategories".equals(call.name()))
                return new Result(call.name(),true,"Categorias ativas consultadas; respeite hasMore e nextCursor.",result);
            if(result instanceof br.com.gabinetedigital.finance.ExpenseMetrics)
                return new Result(call.name(),true,"Balanço calculado no banco do app para todo o período e filtros informados.",result);
            if(result instanceof ExpenseSearchService.ExpenseSearchPage page)
                return new Result(call.name(),true,"Página de despesas consultada. Respeite hasMore e nextCursor; a página não representa o histórico completo.",page);
            return new Result(call.name(),true,isWrite(call.name())?"Registro salvo no banco local.":"Consulta realizada; limite de 50 registros.",result);
        } catch (CategoryResolutionException ex) {
            return new Result(call.name(),false,ex.getMessage(),new CategoryProblem(ex.reason().name()));
        } catch (NoSuchElementException ex) {
            return failure(call.name(),"Negocio ou registro nao encontrado. Consulte os negocios e esclareca a referencia.");
        } catch (org.springframework.dao.DataIntegrityViolationException | IllegalStateException ex) {
            return failure(call.name(),"Conflito no registro. Nao repetir com outro identificador sem verificar os dados.");
        } catch (Exception ex) {
            return failure(call.name(),"Argumentos invalidos ou operacao indisponivel. Confira os dados antes de tentar novamente.");
        }
    }
    private static boolean isCategoryId(String value) {
        return value.strip().matches("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    private Object readFinancialSpreadsheet(SpreadsheetReadQuery query) {
        return switch (query.operation().strip().toLowerCase(Locale.ROOT)) {
            case "schema" -> spreadsheetSchema.read(query.cursor(),query.limit(),query.sampleRows());
            case "list_tabs" -> financeSpreadsheets.listSpreadsheetTabs();
            case "read_range" -> {
                if (query.tab() == null || query.range() == null)
                    throw new IllegalArgumentException("Para ler dados, informe a aba e o intervalo A1.");
                yield financeSpreadsheets.readSpreadsheetRange(query.tab(), query.range());
            }
            default -> throw new IllegalArgumentException("Consulta de planilha não reconhecida.");
        };
    }

    private SpreadsheetEditQuery validatedSpreadsheetEdit(JsonNode args) {
        SpreadsheetEditQuery query=validated(args,SpreadsheetEditQuery.class);
        String operation=query.operation().strip().toLowerCase(Locale.ROOT);
        if (!Set.of("create_tab","write_cells","clear_range","rename_tab","delete_tab","format_range").contains(operation))
            throw new IllegalArgumentException("Operação de planilha não reconhecida.");
        List<String> headers=query.headers()==null?List.of():query.headers();
        List<GoogleFinanceSpreadsheetGateway.SpreadsheetCell> cells=query.cells()==null?List.of():query.cells();
        SpreadsheetEditQuery normalized=switch(operation) {
            case "create_tab" -> new SpreadsheetEditQuery(operation,null,query.title(),null,headers,cells,null);
            case "write_cells" -> new SpreadsheetEditQuery(operation,query.tab(),null,null,List.of(),cells,null);
            case "clear_range" -> new SpreadsheetEditQuery(operation,query.tab(),null,query.range(),List.of(),List.of(),null);
            case "rename_tab" -> new SpreadsheetEditQuery(operation,query.tab(),query.title(),null,List.of(),List.of(),null);
            case "delete_tab" -> new SpreadsheetEditQuery(operation,query.tab(),null,null,List.of(),List.of(),null);
            case "format_range" -> new SpreadsheetEditQuery(operation,query.tab(),null,query.range(),List.of(),List.of(),query.format());
            default -> throw new IllegalArgumentException("Operação de planilha não reconhecida.");
        };
        financeSpreadsheets.validateSpreadsheetEdit(new GoogleFinanceSpreadsheetGateway.SpreadsheetEdit(
            normalized.operation(),normalized.tab(),normalized.title(),normalized.range(),normalized.headers(),
            normalized.cells(),normalized.format()));
        return normalized;
    }

    private String serializeSpreadsheetEdit(SpreadsheetEditQuery query) {
        var root=mapper.createObjectNode();
        root.put("operation",query.operation());
        putNullable(root,"tab",query.tab());
        putNullable(root,"title",query.title());
        putNullable(root,"range",query.range());
        putNullable(root,"format",query.format());
        var headers=mapper.createArrayNode();
        query.headers().forEach(headers::add);
        root.set("headers",headers);
        var cells=mapper.createArrayNode();
        for (var cell:query.cells()) {
            var item=mapper.createObjectNode();
            if (cell==null) {
                item.putNull("cell"); item.putNull("value"); item.putNull("formula"); item.putNull("valueType");
            } else {
                putNullable(item,"cell",cell.cell());
                putNullable(item,"value",cell.value());
                putNullable(item,"formula",cell.formula());
                putNullable(item,"valueType",cell.valueType());
            }
            cells.add(item);
        }
        root.set("cells",cells);
        return mapper.writeValueAsString(root);
    }

    private static void putNullable(tools.jackson.databind.node.ObjectNode object, String name, String value) {
        if (value == null) object.putNull(name); else object.put(name,value);
    }

    private CalendarEventInput normalizeCalendarEvent(CalendarEventInput input) {
        if (input.description()!=null && input.description().length()>1000)
            throw new IllegalArgumentException("Descrição do evento excede o limite.");
        ZoneId zone=input.timeZone()==null || input.timeZone().isBlank()
            ? defaultTimeZone : ZoneId.of(input.timeZone());
        boolean timed=input.startsAt()!=null || input.endsAt()!=null;
        boolean allDay=input.allDayDate()!=null;
        if (timed==allDay) throw new IllegalArgumentException("Informe horário ou data de dia inteiro.");
        if (timed) {
            if (input.startsAt()==null)
                throw new IllegalArgumentException("Horário inicial obrigatório.");
            OffsetDateTime start=OffsetDateTime.parse(input.startsAt());
            OffsetDateTime end=input.endsAt()==null ? start.plusMinutes(30) : OffsetDateTime.parse(input.endsAt());
            if (!end.isAfter(start)) throw new IllegalArgumentException("Horário final precisa ser posterior ao inicial.");
            if(input.reminderMinutesBefore()!=null && !start.minusMinutes(input.reminderMinutesBefore()).toInstant().isAfter(clock.instant()))
                throw new IllegalArgumentException("O horário solicitado para o aviso já passou. Escolha outro horário de aviso.");
            return new CalendarEventInput(input.title().strip(),input.description(),start.toString(),end.toString(),null,zone.getId(),input.reminderMinutesBefore());
        }
        LocalDate.parse(input.allDayDate());
        if(input.reminderMinutesBefore()!=null) throw new IllegalArgumentException("Aviso com antecedência exige evento com horário.");
        return new CalendarEventInput(input.title().strip(),input.description(),null,null,input.allDayDate(),zone.getId(),null);
    }
    private String taskNotes(CreateGoogleTaskQuery query) {
        var notes=new ArrayList<String>();
        notes.add("Prioridade: "+(query.priority()==null ? Priority.MEDIUM : query.priority()).name());
        if(query.businessId()!=null) {
            BusinessResolution resolution=businesses.resolve(query.businessId().toString(),null);
            if(resolution.status()!=BusinessResolution.Status.RESOLVED)
                throw new NoSuchElementException("Negocio nao encontrado.");
            BusinessView business=resolution.candidates().getFirst();
            notes.add("Negócio: "+business.name()+" ("+business.financialContext()+")");
        }
        if(query.notes()!=null&&!query.notes().isBlank()) notes.add(query.notes().strip());
        return String.join("\n",notes);
    }
    private <T> T validated(JsonNode node,Class<T> type) {
        var value=mapper.treeToValue(node,type);
        if (!validator.validate(value).isEmpty()) throw new IllegalArgumentException("Campos invalidos.");
        return value;
    }
    private JsonNode withNullableDefaults(JsonNode node,String... names) {
        if(!(node instanceof tools.jackson.databind.node.ObjectNode object))
            throw new IllegalArgumentException("Argumentos inválidos.");
        var copy=object.deepCopy();
        for(String name:names)if(!copy.has(name))copy.putNull(name);
        return copy;
    }
    private UUID parseOptionalUuid(String value) {
        return value==null||value.isBlank()?null:UUID.fromString(value.strip());
    }
    private Result failure(String name,String message) { return new Result(name,false,message,null); }
}
