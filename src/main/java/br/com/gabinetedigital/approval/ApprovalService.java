package br.com.gabinetedigital.approval;

import br.com.gabinetedigital.ai.ActionAutonomy;
import br.com.gabinetedigital.ai.ActionPolicyCatalog;
import br.com.gabinetedigital.expense.ExpenseRepository;
import br.com.gabinetedigital.expense.ExpenseMutationService;
import br.com.gabinetedigital.finance.GoogleFinanceSpreadsheetGateway;
import br.com.gabinetedigital.finance.FinanceSpreadsheetEditOperationService;
import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.google.GoogleAuthorizationRequiredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthNotConfiguredException;
import br.com.gabinetedigital.integration.google.GoogleScopeRequiredException;
import br.com.gabinetedigital.integration.calendar.CalendarGateway;
import br.com.gabinetedigital.integration.calendar.CreateCalendarEventCommand;
import br.com.gabinetedigital.integration.tasks.GoogleTasksGateway;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobSubmission;
import br.com.gabinetedigital.task.TaskStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Persists immutable approval requests and executes their approved external actions. */
@Service
public class ApprovalService {
    private static final int MAX_PARAMETERS_LENGTH = 32_000;
    private static final RowMapper<PendingAction> MAPPER = ApprovalService::mapAction;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ActionPolicyCatalog policies;
    private final GoogleTasksGateway googleTasks;
    private final CalendarGateway calendar;
    private final ExpenseRepository expenses;
    private final GoogleFinanceSpreadsheetGateway financeSpreadsheets;
    private final FinanceSpreadsheetEditOperationService financeEditOperations;
    private final JobQueueService jobs;
    private final boolean spreadsheetsEnabled;
    private final Duration ttl;
    private ExpenseMutationService expenseMutations;

    public ApprovalService(JdbcTemplate jdbc, ObjectMapper mapper, ActionPolicyCatalog policies,
                           GoogleTasksGateway googleTasks,
                           CalendarGateway calendar, ExpenseRepository expenses, JobQueueService jobs,
                           GoogleFinanceSpreadsheetGateway financeSpreadsheets,
                           @Value("${app.google.spreadsheets.enabled:false}") boolean spreadsheetsEnabled,
                           @Value("${app.approval.ttl:PT15M}") Duration ttl) {
        this(jdbc, mapper, policies, googleTasks, calendar, expenses, jobs, financeSpreadsheets,
            spreadsheetsEnabled, ttl, new FinanceSpreadsheetEditOperationService(jdbc, mapper));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void configureExpenseMutations(ExpenseMutationService service) { this.expenseMutations=service; }

    @org.springframework.beans.factory.annotation.Autowired
    public ApprovalService(JdbcTemplate jdbc, ObjectMapper mapper, ActionPolicyCatalog policies,
                           GoogleTasksGateway googleTasks, CalendarGateway calendar, ExpenseRepository expenses,
                           JobQueueService jobs, GoogleFinanceSpreadsheetGateway financeSpreadsheets,
                           @Value("${app.google.spreadsheets.enabled:false}") boolean spreadsheetsEnabled,
                           @Value("${app.approval.ttl:PT15M}") Duration ttl,
                           FinanceSpreadsheetEditOperationService financeEditOperations) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.policies = policies;
        this.googleTasks = googleTasks;
        this.calendar = calendar;
        this.expenses = expenses;
        this.jobs = jobs;
        this.financeSpreadsheets = financeSpreadsheets;
        this.financeEditOperations = financeEditOperations;
        this.spreadsheetsEnabled = spreadsheetsEnabled;
        if (ttl == null || ttl.isZero() || ttl.isNegative() || ttl.compareTo(Duration.ofHours(24)) > 0)
            throw new IllegalArgumentException("A validade da aprovacao deve ser maior que zero e no maximo 24 horas.");
        this.ttl = ttl;
    }

    /**
     * Stores a server-identified proposal. The caller must not use an id or payload supplied as approval by the LLM.
     * Reusing an id with the same content returns the existing proposal and never extends its expiry.
     */
    @Transactional
    public PendingAction propose(UUID id, UUID sourceRequestId, long userId, String actionName, String parametersJson) {
        return propose(id, sourceRequestId, userId, actionName, parametersJson, null);
    }

    @Transactional
    public PendingAction propose(UUID id, UUID sourceRequestId, long userId, String actionName, String parametersJson,
                                 GoogleFinanceSpreadsheetGateway.SpreadsheetEditPrecondition editPrecondition) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sourceRequestId, "sourceRequestId");
        if (userId <= 0) throw new IllegalArgumentException("Usuario invalido.");
        var policy = policies.require(actionName);
        if (policy.autonomy() != ActionAutonomy.REQUIRES_APPROVAL || !policy.available())
            throw new IllegalArgumentException("Acao nao esta disponivel para aprovacao.");
        if ("editFinancialSpreadsheet".equals(actionName) != (editPrecondition != null))
            throw new IllegalArgumentException("A edição financeira exige uma pré-condição capturada antes da aprovação.");

        String canonicalParameters = canonicalParameters(parametersJson);
        String hash = sha256(canonicalParameters);
        jdbc.query("select id from approval_idempotency_guard where id = 1 for update",
            (rs, rowNum) -> rs.getInt("id")).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Protecao de idempotencia de aprovacao nao inicializada."));

        var existing = findById(id);
        if (existing.isPresent()) {
            var previous = existing.get();
            if (!previous.sourceRequestId().equals(sourceRequestId) || previous.userId() != userId
                || !previous.actionName().equals(actionName) || !previous.parametersSha256().equals(hash)
                || !previous.parametersJson().equals(canonicalParameters))
                throw new IllegalStateException("Identificador de aprovacao reutilizado com dados diferentes.");
            verifyHash(previous);
            if (editPrecondition != null) financeEditOperations.register(id, editPrecondition);
            return previous;
        }

        Instant now = Instant.now();
        Instant expiresAt = now.plus(ttl);
        jdbc.update("""
            insert into pending_actions
                (id, source_request_id, user_id, action_name, parameters_json, parameters_sha256,
                 status, created_at, expires_at, resolved_at)
            values (?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, null)
            """, id, sourceRequestId, userId, actionName, canonicalParameters, hash,
            Timestamp.from(now), Timestamp.from(expiresAt));
        if (editPrecondition != null) financeEditOperations.register(id, editPrecondition);
        return findById(id).orElseThrow(() -> new IllegalStateException("Acao pendente nao foi persistida."));
    }

    /** Ownership is part of the lookup, so callers cannot distinguish another user's ID from a missing one. */
    @Transactional(readOnly = true)
    public Optional<PendingAction> find(UUID id, long userId) {
        Objects.requireNonNull(id, "id");
        if (userId <= 0) return Optional.empty();
        var result = jdbc.query("select * from pending_actions where id = ? and user_id = ?", MAPPER, id, userId);
        if (result.isEmpty()) return Optional.empty();
        verifyHash(result.getFirst());
        return Optional.of(result.getFirst());
    }

    /** Claims the decision in a short database update before invoking any external provider. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ApprovalResolution decide(UUID id, long userId, ApprovalDecision decision) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(decision, "decision");
        if (userId <= 0) return new ApprovalResolution(null, ApprovalOutcome.NOT_FOUND, "Solicitação não encontrada.");
        var rows = jdbc.query("""
            select * from pending_actions where id = ? and user_id = ?
            """, MAPPER, id, userId);
        if (rows.isEmpty()) return new ApprovalResolution(null, ApprovalOutcome.NOT_FOUND, "Solicitação não encontrada.");
        PendingAction action = rows.getFirst();
        verifyHash(action);
        Instant now = Instant.now();
        if (action.status() == PendingActionStatus.APPROVED && decision == ApprovalDecision.APPROVE
            && "editFinancialSpreadsheet".equals(action.actionName()))
            return recoverFinancialSpreadsheetEdit(action, now);
        if (action.status() == PendingActionStatus.APPROVED && decision == ApprovalDecision.APPROVE
            && Set.of("updateExpense","deleteExpense").contains(action.actionName()))
            return executeExpenseMutation(action, now);
        if (action.status() != PendingActionStatus.PENDING)
            return new ApprovalResolution(action, ApprovalOutcome.ALREADY_RESOLVED, "Esta solicitação já foi resolvida.");
        if (!action.expiresAt().isAfter(now)) {
            if (!resolvePendingStatus(id, PendingActionStatus.EXPIRED, now))
                return alreadyResolved(id);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.EXPIRED, now),
                ApprovalOutcome.EXPIRED, "A solicitação expirou. Envie um novo pedido se ainda quiser executá-la.");
        }
        if (decision == ApprovalDecision.CANCEL) {
            if (!resolvePendingStatus(id, PendingActionStatus.CANCELLED, now))
                return alreadyResolved(id);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now),
                ApprovalOutcome.CANCELLED, "Solicitação cancelada; nada foi executado.");
        }

        int claimed = jdbc.update("""
            update pending_actions set status = 'APPROVED', resolved_at = ?
            where id = ? and user_id = ? and status = 'PENDING' and expires_at > ?
            """, Timestamp.from(now), id, userId, Timestamp.from(now));
        if (claimed != 1) return alreadyResolved(id);
        PendingAction claimedAction = withStatus(action, PendingActionStatus.APPROVED, now);

        ApprovalResolution resolution = switch (claimedAction.actionName()) {
            case "completeTask" -> completeTask(claimedAction, now);
            case "createCalendarEvent" -> createCalendarEvent(claimedAction, now);
            case "writeFinancialSheet" -> writeFinancialSheet(claimedAction, now);
            case "editFinancialSpreadsheet" -> editFinancialSpreadsheet(claimedAction, now);
            case "updateExpense", "deleteExpense" -> executeExpenseMutation(claimedAction, now);
            default -> throw new IllegalStateException("Ainda não há executor habilitado para esta operação.");
        };
        if (resolution.outcome() == ApprovalOutcome.BLOCKED || resolution.outcome() == ApprovalOutcome.RETRYABLE_FAILURE) {
            restorePending(id);
            return new ApprovalResolution(withPending(claimedAction), resolution.outcome(), resolution.message());
        }
        return resolution;
    }

    private ApprovalResolution executeExpenseMutation(PendingAction action,Instant now) {
        if(expenseMutations==null)throw new IllegalStateException("O serviço de alteração de despesas está indisponível.");
        var result=expenseMutations.applyApproved(action.id(),action.userId(),action.actionName(),action.parametersJson());
        if("STALE".equals(result.status()))return new ApprovalResolution(
            withStatus(action,PendingActionStatus.CANCELLED,now),ApprovalOutcome.STALE,result.message());
        if("CONFLICT".equals(result.status()))return new ApprovalResolution(
            withStatus(action,PendingActionStatus.EXECUTED,now),ApprovalOutcome.UNKNOWN,result.message());
        return new ApprovalResolution(withStatus(action,PendingActionStatus.EXECUTED,now),ApprovalOutcome.EXECUTED,result.message());
    }

    private ApprovalResolution writeFinancialSheet(PendingAction action, Instant now) {
        if (!spreadsheetsEnabled)
            return new ApprovalResolution(action, ApprovalOutcome.BLOCKED,
                "A integração de planilhas está desligada; nada foi exportado.");
        List<UUID> expenseIds = spreadsheetExpenseIds(action.parametersJson());
        if (expenses.findAllById(expenseIds).size() != expenseIds.size()) {
            updateStatus(action.id(), PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now),
                ApprovalOutcome.STALE, "Uma ou mais despesas já não estão disponíveis; nada foi exportado.");
        }
        try {
            var payload = mapper.writeValueAsString(new FinanceSheetSyncJob(action.id(), action.userId(), expenseIds));
            jobs.enqueue(new JobSubmission("FINANCE.SHEET_SYNC", payload, 3));
        } catch (Exception failure) {
            throw new IllegalStateException("Não foi possível enfileirar a exportação financeira.");
        }
        updateStatus(action.id(), PendingActionStatus.EXECUTED, now);
        return new ApprovalResolution(withStatus(action, PendingActionStatus.EXECUTED, now),
            ApprovalOutcome.EXECUTED, "Exportação aprovada e adicionada à fila; avisarei quando terminar.");
    }

    private ApprovalResolution recoverFinancialSpreadsheetEdit(PendingAction action, Instant now) {
        var operation=financeEditOperations.recover(action.id());
        if("VERIFIED".equals(operation.status())) {
            updateStatus(action.id(),PendingActionStatus.EXECUTED,now);
            return new ApprovalResolution(withStatus(action,PendingActionStatus.EXECUTED,now),ApprovalOutcome.EXECUTED,
                "A alteração já havia sido confirmada. Recuperei o resultado sem repetir a escrita.");
        }
        if("CONFLICT".equals(operation.status())) {
            updateStatus(action.id(),PendingActionStatus.CANCELLED,now);
            return new ApprovalResolution(withStatus(action,PendingActionStatus.CANCELLED,now),ApprovalOutcome.STALE,
                "A proposta ficou desatualizada e foi cancelada. Faça um novo pedido com o estado atual.");
        }
        if("PENDING".equals(operation.status())) {
            restorePending(action.id());
            return new ApprovalResolution(withPending(action),ApprovalOutcome.BLOCKED,
                "A escrita não chegou a iniciar. Confira a conexão e aprove novamente antes de a proposta expirar.");
        }
        if("APPLYING".equals(operation.status()))
            return new ApprovalResolution(action,ApprovalOutcome.RETRYABLE_FAILURE,
                "A alteração ainda está em processamento. Não iniciei outra execução.");
        return new ApprovalResolution(action,ApprovalOutcome.UNKNOWN,
            "A execução anterior ficou inconclusiva. Não repeti a escrita; confira a planilha antes de fazer um novo pedido.");
    }

    private ApprovalResolution editFinancialSpreadsheet(PendingAction action, Instant now) {
        if (!spreadsheetsEnabled)
            return new ApprovalResolution(action, ApprovalOutcome.BLOCKED,
                "A integração de planilhas está desligada; nada foi alterado.");
        JsonNode parameters;
        GoogleFinanceSpreadsheetGateway.SpreadsheetEdit edit;
        try {
            parameters = mapper.readTree(action.parametersJson());
            Set<String> names = new HashSet<>();
            if (parameters != null && parameters.isObject()) parameters.propertyNames().forEach(names::add);
            if (parameters == null || !parameters.isObject()
                || !names.equals(Set.of("operation", "tab", "title", "range", "headers", "cells", "format")))
                throw new IllegalArgumentException("Parâmetros inválidos.");
            edit = mapper.treeToValue(parameters,
                GoogleFinanceSpreadsheetGateway.SpreadsheetEdit.class);
        } catch (Exception failure) {
            updateStatus(action.id(), PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now),
                ApprovalOutcome.STALE, "A proposta está incompleta e foi cancelada sem alterar a planilha. Envie o pedido novamente.");
        }

        FinanceSpreadsheetEditOperationService.EditOperation operation;
        try {
            operation = financeEditOperations.begin(action.id());
        } catch (RuntimeException failure) {
            updateStatus(action.id(), PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now), ApprovalOutcome.STALE,
                "Esta proposta não tem a conferência de estado exigida. Cancelei sem alterar a planilha; envie o pedido novamente.");
        }
        if ("VERIFIED".equals(operation.status())) {
            updateStatus(action.id(), PendingActionStatus.EXECUTED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.EXECUTED, now), ApprovalOutcome.EXECUTED,
                "A alteração desta proposta já havia sido confirmada; não repeti a escrita.");
        }
        if ("UNKNOWN".equals(operation.status())) {
            updateStatus(action.id(), PendingActionStatus.APPROVED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.APPROVED, now), ApprovalOutcome.UNKNOWN,
                "A execução anterior ficou inconclusiva. Não repeti a alteração; confira a planilha antes de fazer um novo pedido.");
        }
        if ("CONFLICT".equals(operation.status())) {
            updateStatus(action.id(), PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now), ApprovalOutcome.STALE,
                "A proposta ficou desatualizada e foi cancelada. Confira o estado atual e faça um novo pedido.");
        }
        if ("APPLYING".equals(operation.status()) && !operation.claimed())
            return new ApprovalResolution(action, ApprovalOutcome.RETRYABLE_FAILURE,
                "Esta alteração ainda está em processamento. Aguarde alguns minutos antes de conferir o resultado.");
        if (!"APPLYING".equals(operation.status())) {
            updateStatus(action.id(), PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now), ApprovalOutcome.STALE,
                "O estado da aprovação não permite executar esta alteração; envie o pedido novamente.");
        }

        GoogleFinanceSpreadsheetGateway.SpreadsheetEditPrecondition precondition;
        try {
            precondition = mapper.readValue(operation.preconditionJson(),
                GoogleFinanceSpreadsheetGateway.SpreadsheetEditPrecondition.class);
        } catch (Exception invalidPrecondition) {
            financeEditOperations.finish(action.id(), "CONFLICT", "Pré-condição inválida.");
            updateStatus(action.id(), PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now), ApprovalOutcome.STALE,
                "A conferência salva para esta proposta está inválida. Cancelei sem alterar a planilha.");
        }
        try {
            String result = financeSpreadsheets.executeSpreadsheetEdit(edit, precondition);
            financeEditOperations.finish(action.id(), "VERIFIED", null);
            updateStatus(action.id(), PendingActionStatus.EXECUTED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.EXECUTED, now),
                ApprovalOutcome.EXECUTED, "✅ Alteração feita na planilha.\n" + result);
        } catch (IllegalArgumentException failure) {
            financeEditOperations.finish(action.id(), "CONFLICT", failure.getClass().getSimpleName());
            updateStatus(action.id(), PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now),
                ApprovalOutcome.STALE, "A planilha mudou depois da proposta. Não apliquei a alteração; confira o estado atual e envie um novo pedido.");
        } catch (GoogleAuthorizationRequiredException | GoogleOAuthNotConfiguredException | GoogleScopeRequiredException failure) {
            financeEditOperations.finish(action.id(), "PENDING", failure.getClass().getSimpleName());
            return new ApprovalResolution(action, ApprovalOutcome.BLOCKED,
                "A autorização Google está indisponível. Não alterei a planilha; reconecte a conta e aprove novamente antes de a proposta expirar.");
        } catch (RuntimeException failure) {
            financeEditOperations.finish(action.id(), "UNKNOWN", failure.getClass().getSimpleName());
            updateStatus(action.id(), PendingActionStatus.APPROVED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.APPROVED, now), ApprovalOutcome.UNKNOWN,
                "Não consegui confirmar o resultado da alteração. Não vou repeti-la automaticamente; confira a planilha antes de fazer um novo pedido.");
        }
    }

    private List<UUID> spreadsheetExpenseIds(String parametersJson) {
        try {
            JsonNode parameters = mapper.readTree(parametersJson);
            Set<String> names = new HashSet<>();
            if (parameters != null && parameters.isObject()) parameters.propertyNames().forEach(names::add);
            if (parameters == null || !parameters.isObject() || !names.equals(Set.of("expenseIds")))
                throw new IllegalArgumentException("Parâmetros de exportação inválidos.");
            JsonNode values = parameters.path("expenseIds");
            if (!values.isArray() || values.size() == 0 || values.size() > 20)
                throw new IllegalArgumentException("Quantidade de despesas inválida.");
            List<UUID> ids = new ArrayList<>();
            Set<UUID> distinct = new HashSet<>();
            for (JsonNode value : values) {
                UUID id = UUID.fromString(value.asString());
                if (!distinct.add(id)) throw new IllegalArgumentException("Despesa repetida na exportação.");
                ids.add(id);
            }
            return List.copyOf(ids);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Parâmetros da exportação financeira inválidos.");
        }
    }

    public record FinanceSheetSyncJob(UUID actionId, long recipient, List<UUID> expenseIds) {
        public FinanceSheetSyncJob { expenseIds = List.copyOf(expenseIds); }
    }

    private ApprovalResolution completeTask(PendingAction action, Instant now) {
        TaskParameters parameters = taskParameters(action.parametersJson());
        var current = googleTasks.getTask(parameters.taskId());
        if (current.status() == IntegrationStatus.DISCONNECTED)
            return new ApprovalResolution(action, ApprovalOutcome.BLOCKED,
                "A autorização do Google Tasks está indisponível. Reconecte a conta e aprove novamente antes de o pedido expirar.");
        if (current.status() == IntegrationStatus.ERROR) {
            if (current.message().contains("não existe mais")) {
                updateStatus(action.id(), PendingActionStatus.CANCELLED, now);
                return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now),
                    ApprovalOutcome.STALE, "A tarefa não existe mais; nada foi alterado.");
            }
            return new ApprovalResolution(action, ApprovalOutcome.RETRYABLE_FAILURE,
                "Não consegui consultar a tarefa no Google Tasks. Confira a conexão e tente aprovar novamente.");
        }
        if (current.value().status() != TaskStatus.PENDING) {
            updateStatus(action.id(), PendingActionStatus.EXECUTED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.EXECUTED, now),
                ApprovalOutcome.EXECUTED, "A tarefa já estava concluída no Google Tasks.");
        }
        var completed = googleTasks.completeTask(parameters.taskId());
        if (completed.status() == IntegrationStatus.DISCONNECTED)
            return new ApprovalResolution(action, ApprovalOutcome.BLOCKED,
                "A autorização do Google Tasks está indisponível. Reconecte a conta e aprove novamente antes de o pedido expirar.");
        if (completed.status() == IntegrationStatus.ERROR)
            return new ApprovalResolution(action, ApprovalOutcome.RETRYABLE_FAILURE,
                "Não consegui concluir a tarefa no Google Tasks. Confira a tarefa e tente aprovar novamente.");
        updateStatus(action.id(), PendingActionStatus.EXECUTED, now);
        return new ApprovalResolution(withStatus(action, PendingActionStatus.EXECUTED, now),
            ApprovalOutcome.EXECUTED, "Tarefa concluída: " + completed.value().title());
    }

    private ApprovalResolution createCalendarEvent(PendingAction action, Instant now) {
        CalendarEventParameters parameters = calendarParameters(action.parametersJson());
        Instant startsAt = parameters.startsAt() == null ? null : OffsetDateTime.parse(parameters.startsAt()).toInstant();
        Instant endsAt = parameters.endsAt() == null ? null : OffsetDateTime.parse(parameters.endsAt()).toInstant();
        LocalDate allDayDate = parameters.allDayDate() == null ? null : LocalDate.parse(parameters.allDayDate());
        ZoneId timeZone = ZoneId.of(parameters.timeZone());
        String eventId = sha256(action.id().toString()).substring(0, 32);
        var result = calendar.createEvent(new CreateCalendarEventCommand(eventId, parameters.title(),
            parameters.description(), startsAt, endsAt, allDayDate, timeZone));
        if (result.status() == IntegrationStatus.DISCONNECTED)
            return new ApprovalResolution(action, ApprovalOutcome.BLOCKED,
                "A Agenda Google está desconectada. Reconecte a conta e aprove novamente antes de o pedido expirar.");
        if (result.status() == IntegrationStatus.ERROR)
            return new ApprovalResolution(action, ApprovalOutcome.RETRYABLE_FAILURE,
                "Não consegui confirmar a criação do evento. Confira a Agenda e toque em Aprovar novamente se ele não estiver lá.");
        if(parameters.reminderMinutesBefore()!=null) {
            var event=result.value();
            int changed=jdbc.update("update calendar_notice_preferences set minutes_before=? where calendar_id=? and event_id=?",
                parameters.reminderMinutesBefore(),event.calendarId(),event.id());
            if(changed==0) jdbc.update("insert into calendar_notice_preferences (calendar_id,event_id,minutes_before,created_at) values (?,?,?,?)",
                event.calendarId(),event.id(),parameters.reminderMinutesBefore(),Timestamp.from(now));
        }
        updateStatus(action.id(), PendingActionStatus.EXECUTED, now);
        return new ApprovalResolution(withStatus(action, PendingActionStatus.EXECUTED, now),
            ApprovalOutcome.EXECUTED, "Evento criado na Agenda: " + result.value().title()
                +(parameters.reminderMinutesBefore()==null ? "" : ". Aviso no Telegram: "+parameters.reminderMinutesBefore()+" minutos antes."));
    }

    private CalendarEventParameters calendarParameters(String parametersJson) {
        try {
            JsonNode parameters = mapper.readTree(parametersJson);
            Set<String> expected = Set.of("title", "description", "startsAt", "endsAt", "allDayDate", "timeZone");
            var names = new HashSet<String>();
            if (parameters != null && parameters.isObject()) parameters.propertyNames().forEach(names::add);
            names.remove("reminderMinutesBefore"); // Old pending proposals remain approvable.
            if (parameters == null || !parameters.isObject() || !names.equals(expected))
                throw new IllegalArgumentException("Parâmetros de evento inválidos.");
            String title = parameters.path("title").asString("");
            String description = parameters.path("description").isNull() ? null : parameters.path("description").asString("");
            String startsAt = parameters.path("startsAt").isNull() ? null : parameters.path("startsAt").asString("");
            String endsAt = parameters.path("endsAt").isNull() ? null : parameters.path("endsAt").asString("");
            String allDayDate = parameters.path("allDayDate").isNull() ? null : parameters.path("allDayDate").asString("");
            String timeZone = parameters.path("timeZone").asString("");
            if (title.isBlank() || title.length() > 200 || (description != null && description.length() > 1000)
                || timeZone.isBlank()) throw new IllegalArgumentException("Parâmetros de evento inválidos.");
            boolean timed = startsAt != null || endsAt != null;
            boolean allDay = allDayDate != null;
            if (timed == allDay || (timed && (startsAt == null || endsAt == null)))
                throw new IllegalArgumentException("Parâmetros de horário inválidos.");
            if (timed && !OffsetDateTime.parse(endsAt).isAfter(OffsetDateTime.parse(startsAt)))
                throw new IllegalArgumentException("Horário final precisa ser posterior ao inicial.");
            if (allDay) LocalDate.parse(allDayDate);
            ZoneId.of(timeZone);
            Integer advance=null;
            if(parameters.has("reminderMinutesBefore") && !parameters.path("reminderMinutesBefore").isNull()) {
                var value=parameters.path("reminderMinutesBefore");
                if(!value.isIntegralNumber() || value.asInt()<0 || value.asInt()>10080 || allDay)
                    throw new IllegalArgumentException("Antecedência inválida.");
                advance=value.asInt();
            }
            return new CalendarEventParameters(title, description, startsAt, endsAt, allDayDate, timeZone,advance);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Parâmetros da proposta de evento inválidos.");
        }
    }

    private Optional<PendingAction> findById(UUID id) {
        return jdbc.query("select * from pending_actions where id = ?", MAPPER, id).stream().findFirst();
    }

    private TaskParameters taskParameters(String parametersJson) {
        try {
            JsonNode parameters = mapper.readTree(parametersJson);
            var names = new HashSet<String>();
            if (parameters != null && parameters.isObject()) parameters.propertyNames().forEach(names::add);
            if (parameters == null || !parameters.isObject() || !names.equals(Set.of("taskId", "taskTitle")))
                throw new IllegalArgumentException("Parametros de conclusao invalidos.");
            String taskId = parameters.path("taskId").asString("");
            String taskTitle = parameters.path("taskTitle").asString("");
            if (taskId.isBlank() || taskId.length() > 200 || taskTitle.isBlank() || taskTitle.length() > 500)
                throw new IllegalArgumentException("Identificador ou título inválido.");
            return new TaskParameters(taskId, taskTitle);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Parametros da acao de aprovacao invalidos.");
        }
    }

    public record TaskParameters(String taskId, String taskTitle) {}

    private void updateStatus(UUID id, PendingActionStatus status, Instant resolvedAt) {
        int changed = jdbc.update("""
            update pending_actions set status = ?, resolved_at = ?
            where id = ? and status in ('PENDING', 'APPROVED')
            """, status.name(), Timestamp.from(resolvedAt), id);
        if (changed != 1) throw new IllegalStateException("A proposta já foi resolvida.");
    }

    private boolean resolvePendingStatus(UUID id, PendingActionStatus status, Instant resolvedAt) {
        return jdbc.update("""
            update pending_actions set status = ?, resolved_at = ?
            where id = ? and status = 'PENDING'
            """, status.name(), Timestamp.from(resolvedAt), id) == 1;
    }

    private boolean restorePending(UUID id) {
        return jdbc.update("""
            update pending_actions set status = 'PENDING', resolved_at = null
            where id = ? and status = 'APPROVED'
            """, id) == 1;
    }

    private ApprovalResolution alreadyResolved(UUID id) {
        PendingAction latest = findById(id).orElse(null);
        if (latest != null) verifyHash(latest);
        return new ApprovalResolution(latest, ApprovalOutcome.ALREADY_RESOLVED, "Esta solicitação já foi resolvida.");
    }

    private static PendingAction withStatus(PendingAction action, PendingActionStatus status, Instant resolvedAt) {
        return new PendingAction(action.id(), action.sourceRequestId(), action.userId(), action.actionName(),
            action.parametersJson(), action.parametersSha256(), status, action.createdAt(), action.expiresAt(), resolvedAt);
    }

    private static PendingAction withPending(PendingAction action) {
        return new PendingAction(action.id(), action.sourceRequestId(), action.userId(), action.actionName(),
            action.parametersJson(), action.parametersSha256(), PendingActionStatus.PENDING,
            action.createdAt(), action.expiresAt(), null);
    }

    private String canonicalParameters(String json) {
        if (json == null || json.length() > MAX_PARAMETERS_LENGTH)
            throw new IllegalArgumentException("Parametros da acao excedem o limite.");
        try {
            JsonNode parsed = mapper.readTree(json);
            if (parsed == null || !parsed.isObject())
                throw new IllegalArgumentException("Parametros da acao devem ser um objeto JSON.");
            String canonical = mapper.writeValueAsString(sortRecursively(parsed));
            if (canonical.length() > MAX_PARAMETERS_LENGTH)
                throw new IllegalArgumentException("Parametros da acao excedem o limite.");
            return canonical;
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Parametros da acao nao formam JSON valido.");
        }
    }

    private JsonNode sortRecursively(JsonNode node) {
        if (node.isObject()) {
            var object = mapper.createObjectNode();
            var names = new ArrayList<String>();
            node.propertyNames().forEach(names::add);
            Collections.sort(names);
            for (var name : names) object.set(name, sortRecursively(node.get(name)));
            return object;
        }
        if (node.isArray()) {
            var array = mapper.createArrayNode();
            for (var value : node) array.add(sortRecursively(value));
            return array;
        }
        return node;
    }

    private void verifyHash(PendingAction action) {
        String computed = sha256(action.parametersJson());
        if (!MessageDigest.isEqual(computed.getBytes(StandardCharsets.US_ASCII),
            action.parametersSha256().getBytes(StandardCharsets.US_ASCII)))
            throw new IllegalStateException("Integridade dos parametros da aprovacao invalida.");
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponivel.");
        }
    }

    private static PendingAction mapAction(ResultSet rs, int rowNum) throws SQLException {
        Timestamp resolvedAt = rs.getTimestamp("resolved_at");
        return new PendingAction(rs.getObject("id", UUID.class), rs.getObject("source_request_id", UUID.class),
            rs.getLong("user_id"), rs.getString("action_name"), rs.getString("parameters_json"),
            rs.getString("parameters_sha256"), PendingActionStatus.valueOf(rs.getString("status")),
            rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("expires_at").toInstant(),
            resolvedAt == null ? null : resolvedAt.toInstant());
    }

    public enum ApprovalDecision { APPROVE, CANCEL }
    private record CalendarEventParameters(String title, String description, String startsAt,
                                           String endsAt, String allDayDate, String timeZone, Integer reminderMinutesBefore) {}
    public enum ApprovalOutcome { EXECUTED, CANCELLED, EXPIRED, STALE, ALREADY_RESOLVED, NOT_FOUND,
        BLOCKED, RETRYABLE_FAILURE, UNKNOWN }
    public record ApprovalResolution(PendingAction action, ApprovalOutcome outcome, String message) {}
}
