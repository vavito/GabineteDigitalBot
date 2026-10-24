package br.com.gabinetedigital.approval;

import br.com.gabinetedigital.ai.*;
import br.com.gabinetedigital.task.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class ApprovalPolicyTests {
    private static final long USER_ID = 987654321L;
    @Autowired ActionPolicyCatalog policies;
    @Autowired ToolRegistry tools;
    @Autowired ApprovalService approvals;
    @Autowired AssistantService assistant;
    @Autowired JdbcTemplate jdbc;
    @Autowired TaskService taskService;
    @Autowired TaskRepository tasks;

    @BeforeEach
    void cleanPendingActions() {
        jdbc.update("delete from pending_actions");
    }

    @Test
    void allPublishedToolsHaveAnExplicitPolicyAndApprovalActionsStayUnpublished() {
        var published = tools.definitions(USER_ID).stream().map(definition -> (String) definition.get("name"))
            .collect(java.util.stream.Collectors.toSet());
        var available = policies.all().stream().filter(ActionPolicy::available).map(ActionPolicy::name)
            .collect(java.util.stream.Collectors.toSet());

        assertThat(published).containsExactlyInAnyOrderElementsOf(available);
        assertThat(policies.require("registerExpense").autonomy()).isEqualTo(ActionAutonomy.AUTOMATIC);
        assertThat(policies.require("createTask").autonomy()).isEqualTo(ActionAutonomy.AUTOMATIC);
        assertThat(policies.require("listExpenses").autonomy()).isEqualTo(ActionAutonomy.READ_ONLY);
        assertThat(policies.require("createReminder").available()).isFalse();
        assertThat(policies.require("completeTask").autonomy()).isEqualTo(ActionAutonomy.REQUIRES_APPROVAL);
        assertThat(policies.require("completeTask").available()).isTrue();
        assertThat(policies.require("sendEmail").autonomy()).isEqualTo(ActionAutonomy.REQUIRES_APPROVAL);
        assertThat(policies.require("sendEmail").available()).isFalse();
        assertThat(tools.definitions()).noneMatch(definition -> "completeTask".equals(definition.get("name")));
        assertThat(tools.execute(UUID.randomUUID(), new LlmGateway.ToolCall("call", "sendEmail", "{}"))
            .success()).isFalse();
    }

    @Test
    void pendingActionBindsOwnerRequestActionParametersHashAndExpiryIdempotently() {
        UUID requestId = assistant.respond(UUID.randomUUID(), "teste de pedido para proposta").requestId();
        UUID actionId = UUID.randomUUID();
        long userId = USER_ID;
        UUID taskId = createTask();
        var action = approvals.propose(actionId, requestId, userId, "completeTask", taskParameters(taskId));

        assertThat(action.status()).isEqualTo(PendingActionStatus.PENDING);
        assertThat(action.userId()).isEqualTo(userId);
        assertThat(action.sourceRequestId()).isEqualTo(requestId);
        assertThat(action.actionName()).isEqualTo("completeTask");
        assertThat(action.parametersJson()).isEqualTo(taskParameters(taskId));
        assertThat(action.parametersSha256()).hasSize(64);
        assertThat(action.expiresAt()).isAfter(action.createdAt());
        assertThat(action.expiresAt()).isBetween(action.createdAt().plusSeconds(899), action.createdAt().plusSeconds(901));

        var replay = approvals.propose(actionId, requestId, userId, "completeTask", "{\"taskId\":\""+taskId+"\"}");
        assertThat(replay).isEqualTo(action);
        assertThat(approvals.find(actionId, userId)).contains(action);
        assertThat(approvals.find(actionId, userId + 1)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from pending_actions where id = ?", Integer.class, actionId))
            .isEqualTo(1);
    }

    @Test
    void proposalCannotChangeItsOwnerSourceActionOrParameters() {
        UUID requestId = assistant.respond(UUID.randomUUID(), "pedido para conflito").requestId();
        UUID actionId = UUID.randomUUID();
        UUID taskId = createTask();
        approvals.propose(actionId, requestId, 123L, "completeTask", taskParameters(taskId));

        assertThatThrownBy(() -> approvals.propose(actionId, requestId, 123L, "completeTask",
            "{\"taskId\":\""+UUID.randomUUID()+"\"}"))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> approvals.propose(actionId, requestId, 124L, "completeTask", taskParameters(taskId)))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onlyDeclaredApprovalActionsWithObjectParametersCanBeProposed() {
        UUID requestId = assistant.respond(UUID.randomUUID(), "pedido para validacao").requestId();
        assertThatThrownBy(() -> approvals.propose(UUID.randomUUID(), requestId, 123L,
            "createTask", "{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.propose(UUID.randomUUID(), requestId, 123L,
            "completeTask", "[]")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.propose(UUID.randomUUID(), requestId, 0L,
            "completeTask", "{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> approvals.propose(UUID.randomUUID(), requestId, 123L,
            "unknownAction", "{}")).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("select count(*) from pending_actions", Integer.class)).isZero();
    }

    @Test
    void telegramCompleteTaskToolOnlyCreatesAProposalAndDirectApiCannotUseIt() {
        UUID taskId = createTask();
        var response = assistant.respond(UUID.randomUUID(), null, USER_ID, "concluir " + taskId);
        assertThat(response.status()).isEqualTo("COMPLETED");
        assertThat(response.text()).contains("Aguardando sua confirmacao");
        assertThat(tasks.findById(taskId).orElseThrow().status).isEqualTo(TaskStatus.PENDING);
        var proposalData = (Map<?, ?>) response.toolResults().getFirst().data();
        UUID pendingId = UUID.fromString((String) proposalData.get("pendingActionId"));
        assertThat(approvals.find(pendingId, USER_ID)).isPresent();

        var direct = assistant.respond(UUID.randomUUID(), "concluir " + taskId);
        assertThat(direct.toolResults().getFirst().success()).isFalse();
        assertThat(tasks.findById(taskId).orElseThrow().status).isEqualTo(TaskStatus.PENDING);
    }

    @Test
    void approvalExecutesTaskExactlyOnceAndCancelOrExpiryDoesNotExecute() {
        UUID requestId = assistant.respond(UUID.randomUUID(), "pedido de aprovacao").requestId();
        UUID taskId = createTask();
        UUID actionId = UUID.randomUUID();
        approvals.propose(actionId, requestId, USER_ID, "completeTask", taskParameters(taskId));

        var executed = approvals.decide(actionId, USER_ID, ApprovalService.ApprovalDecision.APPROVE);
        assertThat(executed.outcome()).isEqualTo(ApprovalService.ApprovalOutcome.EXECUTED);
        assertThat(executed.action().status()).isEqualTo(PendingActionStatus.EXECUTED);
        assertThat(tasks.findById(taskId).orElseThrow().status).isEqualTo(TaskStatus.COMPLETED);
        assertThat(approvals.decide(actionId, USER_ID, ApprovalService.ApprovalDecision.APPROVE).outcome())
            .isEqualTo(ApprovalService.ApprovalOutcome.ALREADY_RESOLVED);

        UUID cancelTaskId = createTask();
        UUID cancelId = UUID.randomUUID();
        approvals.propose(cancelId, requestId, USER_ID, "completeTask", taskParameters(cancelTaskId));
        assertThat(approvals.decide(cancelId, USER_ID, ApprovalService.ApprovalDecision.CANCEL).outcome())
            .isEqualTo(ApprovalService.ApprovalOutcome.CANCELLED);
        assertThat(tasks.findById(cancelTaskId).orElseThrow().status).isEqualTo(TaskStatus.PENDING);

        UUID expiredTaskId = createTask();
        UUID expiredId = UUID.randomUUID();
        approvals.propose(expiredId, requestId, USER_ID, "completeTask", taskParameters(expiredTaskId));
        var expiredAt = java.time.Instant.now().minusSeconds(1);
        jdbc.update("update pending_actions set created_at = ?, expires_at = ? where id = ?",
            java.sql.Timestamp.from(expiredAt.minusSeconds(60)), java.sql.Timestamp.from(expiredAt), expiredId);
        assertThat(approvals.decide(expiredId, USER_ID, ApprovalService.ApprovalDecision.APPROVE).outcome())
            .isEqualTo(ApprovalService.ApprovalOutcome.EXPIRED);
        assertThat(tasks.findById(expiredTaskId).orElseThrow().status).isEqualTo(TaskStatus.PENDING);
    }

    private UUID createTask() {
        UUID id = UUID.randomUUID();
        taskService.create(new CreateTask(id, null, "Conferir tarefa " + id, Priority.MEDIUM, null));
        return id;
    }

    private static String taskParameters(UUID taskId) {
        return "{\"taskId\":\"" + taskId + "\"}";
    }
}
