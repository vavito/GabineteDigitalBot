package br.com.gabinetedigital.approval;

import br.com.gabinetedigital.ai.*;
import br.com.gabinetedigital.expense.ExpenseRepository;
import br.com.gabinetedigital.finance.GoogleFinanceSpreadsheetGateway;
import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.calendar.CalendarGateway;
import br.com.gabinetedigital.integration.tasks.*;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.task.TaskStatus;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Current provider contract; approval security does not need a Spring application or real credentials. */
class ApprovalPolicyTests {
    SingleConnectionDataSource source;JdbcTemplate jdbc;ApprovalService approvals;ActionPolicyCatalog policies;
    GoogleTasksGateway tasks;ObjectMapper mapper=new ObjectMapper();
    static final long USER=123;
    static final String PARAMS="{\"taskId\":\"task\",\"taskTitle\":\"Revisar\"}";
    @BeforeEach void prepare() throws Exception {
        source=new SingleConnectionDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL","sa","",true);
        jdbc=new JdbcTemplate(source);jdbc.execute("create table assistant_requests(id uuid primary key)");
        for(String sql:new ClassPathResource("db/migration/V12__pending_actions.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8).split(";"))if(!sql.isBlank())jdbc.execute(sql);
        policies=new ActionPolicyCatalog(mapper);tasks=mock(GoogleTasksGateway.class);
        when(tasks.getTask("task")).thenReturn(IntegrationResult.available(new GoogleTaskRecord("task","Revisar","",TaskStatus.PENDING,null),"ok",false));
        when(tasks.completeTask("task")).thenReturn(IntegrationResult.available(new GoogleTaskRecord("task","Revisar","",TaskStatus.COMPLETED,null),"ok",false));
        approvals=new ApprovalService(jdbc,mapper,policies,tasks,mock(CalendarGateway.class),mock(ExpenseRepository.class),mock(JobQueueService.class),mock(GoogleFinanceSpreadsheetGateway.class),true,Duration.ofMinutes(15));
    }
    @AfterEach void close(){source.destroy();}
    UUID request(){UUID id=UUID.randomUUID();jdbc.update("insert into assistant_requests values(?)",id);return id;}
    PendingAction propose(){return approvals.propose(UUID.randomUUID(),request(),USER,"completeTask",PARAMS);}
    @Test void publishedToolsHaveExplicitAvailablePolicies() throws Exception {
        var tools=mapper.readTree(new ClassPathResource("ai/tools-v1.json").getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        Set<String> names=new HashSet<>();for(var tool:tools){String name=tool.path("name").asString();assertThat(names.add(name)).isTrue();assertThat(policies.require(name).available()).isTrue();}
        policies.validateToolNames(names);
        assertThat(policies.require("editFinancialSpreadsheet").autonomy()).isEqualTo(ActionAutonomy.REQUIRES_APPROVAL);
        assertThat(policies.require("writeFinancialSheet").autonomy()).isEqualTo(ActionAutonomy.REQUIRES_APPROVAL);
        assertThat(policies.require("listExpenseCategories").autonomy()).isEqualTo(ActionAutonomy.READ_ONLY);
        assertThat(policies.require("sendEmail").available()).isFalse();
    }
    @Test void proposalBindsOwnerSourceHashAndExpiryIdempotently() {
        UUID request=request(),id=UUID.randomUUID();var action=approvals.propose(id,request,USER,"completeTask",PARAMS);
        assertThat(approvals.propose(id,request,USER,"completeTask","{\"taskTitle\":\"Revisar\",\"taskId\":\"task\"}")).isEqualTo(action);
        assertThat(action.parametersSha256()).hasSize(64);assertThat(action.expiresAt()).isEqualTo(action.createdAt().plusSeconds(900));
        assertThat(approvals.find(id,USER)).contains(action);assertThat(approvals.find(id,USER+1)).isEmpty();
    }
    @Test void reusedIdCannotChangeOwnerSourceOrParameters() {
        var action=propose();
        assertThatThrownBy(()->approvals.propose(action.id(),action.sourceRequestId(),USER+1,"completeTask",PARAMS)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->approvals.propose(action.id(),request(),USER,"completeTask",PARAMS)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->approvals.propose(action.id(),action.sourceRequestId(),USER,"completeTask","{\"taskId\":\"other\",\"taskTitle\":\"Revisar\"}")).isInstanceOf(IllegalStateException.class);
    }
    @Test void onlyAvailableApprovalActionsAndObjectParametersAreAccepted() {
        UUID request=request();
        for(String name:List.of("registerExpense","sendEmail","unknownAction"))assertThatThrownBy(()->approvals.propose(UUID.randomUUID(),request,USER,name,"{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->approvals.propose(UUID.randomUUID(),request,USER,"completeTask","[]")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->approvals.propose(UUID.randomUUID(),request,0,"completeTask",PARAMS)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->approvals.propose(UUID.randomUUID(),request,USER,"editFinancialSpreadsheet","{}")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void wrongUserCancellationAndExpiryNeverCallProvider() {
        var action=propose();assertThat(approvals.decide(action.id(),USER+1,ApprovalService.ApprovalDecision.APPROVE).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.NOT_FOUND);
        assertThat(approvals.decide(action.id(),USER,ApprovalService.ApprovalDecision.CANCEL).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.CANCELLED);
        var expired=propose();jdbc.update("update pending_actions set created_at=?,expires_at=? where id=?",java.sql.Timestamp.from(Instant.now().minusSeconds(100)),java.sql.Timestamp.from(Instant.now().minusSeconds(1)),expired.id());
        assertThat(approvals.decide(expired.id(),USER,ApprovalService.ApprovalDecision.APPROVE).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.EXPIRED);verifyNoInteractions(tasks);
    }
    @Test void approvedProviderActionRunsOnceAndTamperedPayloadIsRejected() {
        var action=propose();assertThat(approvals.decide(action.id(),USER,ApprovalService.ApprovalDecision.APPROVE).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.EXECUTED);
        assertThat(approvals.decide(action.id(),USER,ApprovalService.ApprovalDecision.APPROVE).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.ALREADY_RESOLVED);verify(tasks,times(1)).completeTask("task");
        var changed=propose();jdbc.update("update pending_actions set parameters_json='{}' where id=?",changed.id());
        assertThatThrownBy(()->approvals.decide(changed.id(),USER,ApprovalService.ApprovalDecision.APPROVE)).isInstanceOf(IllegalStateException.class);verify(tasks,times(1)).completeTask("task");
    }
}
