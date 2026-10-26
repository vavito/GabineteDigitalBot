package br.com.gabinetedigital.approval;

import br.com.gabinetedigital.ai.*;
import br.com.gabinetedigital.expense.ExpenseRepository;
import br.com.gabinetedigital.finance.GoogleFinanceSpreadsheetGateway;
import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.calendar.*;
import br.com.gabinetedigital.integration.tasks.GoogleTasksGateway;
import br.com.gabinetedigital.jobs.JobQueueService;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CalendarNoticeApprovalTests {
    final SingleConnectionDataSource dataSource=new SingleConnectionDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL","sa","",true);
    final JdbcTemplate jdbc=new JdbcTemplate(dataSource);
    final ObjectMapper mapper=new ObjectMapper();
    final CalendarGateway calendar=mock(CalendarGateway.class);
    ApprovalService approvals;
    UUID requestId=UUID.randomUUID();
    @BeforeEach void setup() throws Exception {
        jdbc.execute("create table assistant_requests(id uuid primary key)");
        jdbc.update("insert into assistant_requests values (?)",requestId);
        String sql=new ClassPathResource("db/migration/V12__pending_actions.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        for(String command:sql.split(";")) if(!command.isBlank()) jdbc.execute(command);
        jdbc.execute("create table calendar_notice_preferences(calendar_id varchar,event_id varchar,minutes_before int,created_at timestamp with time zone,primary key(calendar_id,event_id))");
        approvals=new ApprovalService(jdbc,mapper,new ActionPolicyCatalog(mapper),mock(GoogleTasksGateway.class),calendar,
            mock(ExpenseRepository.class),mock(JobQueueService.class),mock(GoogleFinanceSpreadsheetGateway.class),true,Duration.ofMinutes(15));
        when(calendar.createEvent(any())).thenAnswer(a->{CreateCalendarEventCommand c=a.getArgument(0);
            return IntegrationResult.available(new CalendarEvent(c.eventId(),"primary",c.title(),c.startsAt(),c.endsAt(),null,null),"ok",false);
        });
    }
    @AfterEach void close(){dataSource.destroy();}
    PendingAction proposal(Integer advance, boolean legacy) {
        var args=new LinkedHashMap<String,Object>(); args.put("title","Carro");args.put("description",null);
        args.put("startsAt","2027-01-15T14:00:00-03:00");args.put("endsAt","2027-01-15T14:30:00-03:00");
        args.put("allDayDate",null);args.put("timeZone","America/Sao_Paulo");if(!legacy) args.put("reminderMinutesBefore",advance);
        return approvals.propose(UUID.randomUUID(),requestId,123,"createCalendarEvent",mapper.writeValueAsString(args));
    }
    @Test void customNoticeIsSavedOnlyAfterApprovalAndDoubleClickDoesNotDuplicate() {
        var action=proposal(15,false);
        assertThat(jdbc.queryForObject("select count(*) from calendar_notice_preferences",Integer.class)).isZero();
        assertThat(approvals.decide(action.id(),456,ApprovalService.ApprovalDecision.APPROVE).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.NOT_FOUND);
        assertThat(approvals.decide(action.id(),123,ApprovalService.ApprovalDecision.APPROVE).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.EXECUTED);
        assertThat(jdbc.queryForObject("select minutes_before from calendar_notice_preferences",Integer.class)).isEqualTo(15);
        assertThat(approvals.decide(action.id(),123,ApprovalService.ApprovalDecision.APPROVE).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.ALREADY_RESOLVED);
        verify(calendar,times(1)).createEvent(any());
    }
    @Test void legacyProposalStillWorksAndCancelledProposalCreatesNoNotice() {
        var legacy=proposal(null,true);
        assertThat(approvals.decide(legacy.id(),123,ApprovalService.ApprovalDecision.APPROVE).outcome()).isEqualTo(ApprovalService.ApprovalOutcome.EXECUTED);
        var cancelled=proposal(15,false);
        approvals.decide(cancelled.id(),123,ApprovalService.ApprovalDecision.CANCEL);
        assertThat(jdbc.queryForObject("select count(*) from calendar_notice_preferences",Integer.class)).isZero();
        verify(calendar,times(1)).createEvent(any());
    }
}
