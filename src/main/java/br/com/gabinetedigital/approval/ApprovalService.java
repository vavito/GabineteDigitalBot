package br.com.gabinetedigital.approval;

import br.com.gabinetedigital.ai.ActionAutonomy;
import br.com.gabinetedigital.ai.ActionPolicyCatalog;
import br.com.gabinetedigital.task.TaskRepository;
import br.com.gabinetedigital.task.TaskService;
import br.com.gabinetedigital.task.TaskStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Persists approval requests without executing them; confirmation and execution belong to S4.5. */
@Service
public class ApprovalService {
    private static final int MAX_PARAMETERS_LENGTH = 32_000;
    private static final RowMapper<PendingAction> MAPPER = ApprovalService::mapAction;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ActionPolicyCatalog policies;
    private final TaskRepository tasks;
    private final TaskService taskService;
    private final Duration ttl;

    public ApprovalService(JdbcTemplate jdbc, ObjectMapper mapper, ActionPolicyCatalog policies,
                           TaskRepository tasks, TaskService taskService,
                           @Value("${app.approval.ttl:PT15M}") Duration ttl) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.policies = policies;
        this.tasks = tasks;
        this.taskService = taskService;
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
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sourceRequestId, "sourceRequestId");
        if (userId <= 0) throw new IllegalArgumentException("Usuario invalido.");
        var policy = policies.require(actionName);
        if (policy.autonomy() != ActionAutonomy.REQUIRES_APPROVAL || !policy.available())
            throw new IllegalArgumentException("Acao nao esta disponivel para aprovacao.");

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

    /** Resolves a callback once. Completing the local task and marking the action EXECUTED share one transaction. */
    @Transactional
    public ApprovalResolution decide(UUID id, long userId, ApprovalDecision decision) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(decision, "decision");
        if (userId <= 0) return new ApprovalResolution(null, ApprovalOutcome.NOT_FOUND, "Solicitação não encontrada.");
        var rows = jdbc.query("""
            select * from pending_actions where id = ? and user_id = ? for update
            """, MAPPER, id, userId);
        if (rows.isEmpty()) return new ApprovalResolution(null, ApprovalOutcome.NOT_FOUND, "Solicitação não encontrada.");
        PendingAction action = rows.getFirst();
        verifyHash(action);
        Instant now = Instant.now();
        if (action.status() != PendingActionStatus.PENDING)
            return new ApprovalResolution(action, ApprovalOutcome.ALREADY_RESOLVED, "Esta solicitação já foi resolvida.");
        if (!action.expiresAt().isAfter(now)) {
            updateStatus(id, PendingActionStatus.EXPIRED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.EXPIRED, now),
                ApprovalOutcome.EXPIRED, "A solicitação expirou. Envie um novo pedido se ainda quiser executá-la.");
        }
        if (decision == ApprovalDecision.CANCEL) {
            updateStatus(id, PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now),
                ApprovalOutcome.CANCELLED, "Solicitação cancelada; nada foi executado.");
        }

        if (!"completeTask".equals(action.actionName()))
            throw new IllegalStateException("Ainda não há executor habilitado para esta operação.");
        UUID taskId = taskId(action.parametersJson());
        var task = tasks.findByIdForUpdate(taskId).orElse(null);
        if (task == null || task.status != TaskStatus.PENDING) {
            updateStatus(id, PendingActionStatus.CANCELLED, now);
            return new ApprovalResolution(withStatus(action, PendingActionStatus.CANCELLED, now),
                ApprovalOutcome.STALE, "A tarefa não está mais pendente; nada foi alterado.");
        }
        taskService.complete(taskId);
        updateStatus(id, PendingActionStatus.EXECUTED, now);
        return new ApprovalResolution(withStatus(action, PendingActionStatus.EXECUTED, now),
            ApprovalOutcome.EXECUTED, "Tarefa concluída: " + task.description);
    }

    private Optional<PendingAction> findById(UUID id) {
        return jdbc.query("select * from pending_actions where id = ?", MAPPER, id).stream().findFirst();
    }

    private UUID taskId(String parametersJson) {
        try {
            JsonNode parameters = mapper.readTree(parametersJson);
            var names = new HashSet<String>();
            if (parameters != null && parameters.isObject()) parameters.propertyNames().forEach(names::add);
            if (parameters == null || !parameters.isObject() || !names.equals(Set.of("taskId")))
                throw new IllegalArgumentException("Parametros de conclusao invalidos.");
            return UUID.fromString(parameters.path("taskId").asString());
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Parametros da acao de aprovacao invalidos.");
        }
    }

    private void updateStatus(UUID id, PendingActionStatus status, Instant resolvedAt) {
        int changed = jdbc.update("""
            update pending_actions set status = ?, resolved_at = ?
            where id = ? and status = 'PENDING'
            """, status.name(), Timestamp.from(resolvedAt), id);
        if (changed != 1) throw new IllegalStateException("A proposta já foi resolvida.");
    }

    private static PendingAction withStatus(PendingAction action, PendingActionStatus status, Instant resolvedAt) {
        return new PendingAction(action.id(), action.sourceRequestId(), action.userId(), action.actionName(),
            action.parametersJson(), action.parametersSha256(), status, action.createdAt(), action.expiresAt(), resolvedAt);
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
    public enum ApprovalOutcome { EXECUTED, CANCELLED, EXPIRED, STALE, ALREADY_RESOLVED, NOT_FOUND }
    public record ApprovalResolution(PendingAction action, ApprovalOutcome outcome, String message) {}
}
