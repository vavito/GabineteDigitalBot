package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.ai.*;
import br.com.gabinetedigital.approval.*;
import br.com.gabinetedigital.conversation.ConversationRepository;
import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.jobs.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TelegramApprovalRoutingTests {
    private final JobQueueService jobs=mock(JobQueueService.class);
    private final AssistantService assistant=mock(AssistantService.class);
    private final ConversationRepository conversations=mock(ConversationRepository.class);
    private final DeliveryService deliveries=mock(DeliveryService.class);
    private final ApprovalService approvals=mock(ApprovalService.class);
    private final TelegramApprovalNotificationService notifications=mock(TelegramApprovalNotificationService.class);
    private final ObjectMapper mapper=new ObjectMapper();
    private final TelegramMessageWorker worker=new TelegramMessageWorker(jobs,assistant,conversations,deliveries,
        approvals,notifications,mapper);

    private void assertApprovalRouted(List<ToolRegistry.Result> preceding) {
        assertApprovalRouted("editFinancialSpreadsheet", preceding);
    }

    private void assertApprovalRouted(String actionName, List<ToolRegistry.Result> preceding) {
        UUID actionId=UUID.randomUUID(), deliveryId=UUID.randomUUID(), jobId=UUID.randomUUID();
        Instant now=Instant.now();
        JobRecord job=new JobRecord(jobId,TelegramWebhookService.JOB_TYPE,
            "{\"updateId\":501,\"userId\":123,\"chatId\":123,\"messageId\":42,\"text\":\"exclua a aba teste\"}",
            JobStatus.PROCESSING,now,1,3,now.plusSeconds(180),"worker",UUID.randomUUID(),null,now,now);
        when(jobs.reserveNext(anyString(),anyString(),any())).thenReturn(Optional.of(job));
        when(conversations.existsById(any())).thenReturn(true);
        List<ToolRegistry.Result> results=new ArrayList<>(preceding);
        results.add(new ToolRegistry.Result(actionName,true,"Aguardando aprovação",
            Map.of("pendingActionId",actionId.toString())));
        var reply=new AssistantResult(UUID.randomUUID(),UUID.randomUUID(),"simulated","test","COMPLETED",
            "Confira a aprovação",results,new LlmGateway.Usage(0,0,0));
        when(assistant.respond(any(),any(),eq(123L),anyString())).thenReturn(reply);
        PendingAction action=new PendingAction(actionId,reply.requestId(),123,actionName,
            "{}","hash",PendingActionStatus.PENDING,now,now.plusSeconds(900),null);
        when(approvals.find(actionId,123)).thenReturn(Optional.of(action));
        when(notifications.enqueue(action,123)).thenReturn(deliveryId);
        boolean hasFailure=preceding.stream().anyMatch(t->!t.success());
        var extra=mock(br.com.gabinetedigital.delivery.DeliveryRecord.class);
        when(extra.id()).thenReturn(deliveryId);
        if(hasFailure) when(deliveries.create(any())).thenReturn(extra);
        var processed=worker.processNext();
        assertThat(processed).isPresent();
        assertThat(processed.orElseThrow().deliveryId()).isEqualTo(deliveryId);
        verify(notifications).enqueue(action,123);
        verify(jobs).complete(jobId,job.claimToken());
        if(hasFailure) verify(deliveries).create(any()); else verifyNoInteractions(deliveries);
    }

    @Test void readBeforeDeleteProposalStillQueuesApprovalButtons() {
        assertApprovalRouted(List.of(new ToolRegistry.Result("readFinancialSpreadsheet",true,"Consulta concluída",
            Map.of("tabs",List.of("Teste de fórmulas")))));
    }
    @Test void multipleReadsAndMalformedResultDoNotHideLaterProposal() {
        assertApprovalRouted(List.of(
            new ToolRegistry.Result("readFinancialSpreadsheet",true,"Consulta",Map.of("values",List.of())),
            new ToolRegistry.Result("readFinancialSpreadsheet",true,"Consulta",Map.of("pendingActionId","invalid")),
            new ToolRegistry.Result("readFinancialSpreadsheet",true,"Consulta",Map.of("locale","pt_BR"))));
    }
    @Test void directProposalAndFailedReadAreHandled() {
        assertApprovalRouted(List.of(new ToolRegistry.Result("readFinancialSpreadsheet",false,"Indisponível",null)));
    }
    @Test void calendarLookupBeforeEventCreationStillQueuesApprovalButtons() {
        assertApprovalRouted("createCalendarEvent",List.of(new ToolRegistry.Result("getCalendarEvents",true,
            "Agenda consultada",Map.of("events",List.of()))));
    }
    @Test void taskLookupBeforeCompletionStillQueuesApprovalButtons() {
        assertApprovalRouted("completeTask",List.of(new ToolRegistry.Result("listTasks",true,
            "Tarefas consultadas",Map.of("tasks",List.of()))));
    }
    @Test void expenseLookupBeforeExportStillQueuesApprovalButtons() {
        assertApprovalRouted("writeFinancialSheet",List.of(new ToolRegistry.Result("listExpenses",true,
            "Despesas consultadas",Map.of("expenses",List.of()))));
    }

    @Test void compoundRequestQueuesEveryApprovalExactlyOnce() {
        UUID jobId=UUID.randomUUID(), requestId=UUID.randomUUID(), one=UUID.randomUUID(), two=UUID.randomUUID();
        Instant now=Instant.now();
        JobRecord job=new JobRecord(jobId,TelegramWebhookService.JOB_TYPE,
            "{\"updateId\":502,\"userId\":123,\"chatId\":123,\"messageId\":43,\"text\":\"Crie dois compromissos\"}",
            JobStatus.PROCESSING,now,1,3,now.plusSeconds(180),"worker",UUID.randomUUID(),null,now,now);
        when(jobs.reserveNext(anyString(),anyString(),any())).thenReturn(Optional.of(job));
        when(conversations.existsById(any())).thenReturn(true);
        var first=new ToolRegistry.Result("createCalendarEvent",true,"Aprovação",Map.of("pendingActionId",one.toString()));
        var second=new ToolRegistry.Result("createCalendarEvent",true,"Aprovação",Map.of("pendingActionId",two.toString()));
        var result=new AssistantResult(requestId,UUID.randomUUID(),"test","test","COMPLETED","Aprovações pendentes",
            List.of(first,second,first),new LlmGateway.Usage(0,0,0));
        when(assistant.respond(any(),any(),eq(123L),anyString())).thenReturn(result);
        for(UUID id:List.of(one,two)) {
            var action=new PendingAction(id,requestId,123,"createCalendarEvent","{}","hash",PendingActionStatus.PENDING,now,now.plusSeconds(900),null);
            when(approvals.find(id,123)).thenReturn(Optional.of(action));
            when(notifications.enqueue(action,123)).thenReturn(UUID.randomUUID());
        }
        assertThat(worker.processNext()).isPresent();
        verify(notifications,times(2)).enqueue(any(),eq(123L));
        verifyNoInteractions(deliveries);
    }

}
