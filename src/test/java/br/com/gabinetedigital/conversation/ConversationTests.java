package br.com.gabinetedigital.conversation;

import br.com.gabinetedigital.ai.*;
import br.com.gabinetedigital.task.TaskRepository;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class ConversationTests {
    @Autowired AssistantService assistant;
    @Autowired AssistantRequestStore store;
    @Autowired AssistantRequestRepository requests;
    @Autowired ConversationRepository conversations;
    @Autowired ConversationMessageRepository messages;
    @Autowired ConversationContext context;
    @Autowired ToolRegistry tools;
    @Autowired TaskRepository tasks;
    @Autowired ObjectMapper mapper;

    @Test void simulatedClarificationPersistsAndCanBeCompletedAcrossServiceInstances() throws Exception {
        long before=tasks.count();
        var first=assistant.respond(UUID.randomUUID(),"""
            tarefa {"businessId":null,"description":"Conferir memoria persistente","dueAt":null}
            """);
        assertThat(first.toolResults().getFirst().success()).isFalse();
        assertThat(tasks.count()).isEqualTo(before);
        var second=service(new SimulatedLlmGateway(mapper),context).respond(UUID.randomUUID(),first.conversationId(),
            "complemento {\"priority\":\"HIGH\"}");
        assertThat(second.conversationId()).isEqualTo(first.conversationId());
        assertThat(second.toolResults().getFirst().success()).isTrue();
        assertThat(tasks.count()).isEqualTo(before+1);
        assertThat(messages.countByConversationId(first.conversationId())).isEqualTo(4);
        var third=assistant.respond(UUID.randomUUID(),first.conversationId(),"complemento {\"priority\":\"LOW\"}");
        assertThat(third.text()).contains("ja foi salvo");
        assertThat(third.toolResults()).isEmpty();
        assertThat(tasks.count()).isEqualTo(before+1);
    }
    @Test void genericGatewayReceivesQuestionAndAnswerInChronologicalOrder() throws Exception {
        var gateway=new RecordingGateway(List.of("Qual a prioridade?","A prioridade e alta."));
        var first=service(gateway,context).respond(UUID.randomUUID(),"Crie a tarefa conferir recibos");
        var second=service(gateway,context).respond(UUID.randomUUID(),first.conversationId(),"Alta");
        assertThat(second.status()).isEqualTo("COMPLETED");
        assertThat(gateway.inputs.get(1)).extracting(item->item.get("content"))
            .containsExactly("Crie a tarefa conferir recibos","Qual a prioridade?","Alta");
        assertThat(gateway.inputs.get(1)).extracting(item->item.get("role"))
            .containsExactly("user","assistant","user");
    }
    @Test void aDifferentConversationCannotSeeThePreviousHistory() throws Exception {
        var gateway=new RecordingGateway(List.of("Entendido.","Nao informado."));
        var service=service(gateway,context);
        var first=service.respond(UUID.randomUUID(),"Meu codigo ficticio e ABC-987");
        var second=service.respond(UUID.randomUUID(),"Qual o codigo?");
        assertThat(second.conversationId()).isNotEqualTo(first.conversationId());
        assertThat(gateway.inputs.get(1)).hasSize(1);
        assertThat(gateway.inputs.get(1).getFirst().get("content")).isEqualTo("Qual o codigo?");
    }
    @Test void replayDoesNotDuplicateMessagesAndCannotMoveRequestToAnotherConversation() {
        var id=UUID.randomUUID();
        var first=assistant.respond(id,"negocios");
        var replay=assistant.respond(id,first.conversationId(),"negocios");
        assertThat(mapper.writeValueAsString(replay)).isEqualTo(mapper.writeValueAsString(first));
        assertThat(messages.countByConversationId(first.conversationId())).isEqualTo(2);
        var other=assistant.respond(UUID.randomUUID(),"tarefas");
        assertThatThrownBy(()->assistant.respond(id,other.conversationId(),"negocios"))
            .isInstanceOf(IllegalStateException.class);
    }
    @Test void missingConversationDoesNotLeaveAnOrphanRequest() {
        var id=UUID.randomUUID();
        assertThatThrownBy(()->assistant.respond(id,UUID.randomUUID(),"Alta"))
            .isInstanceOf(NoSuchElementException.class);
        assertThat(requests.existsById(id)).isFalse();
    }
    @Test void historyIsABoundedSuffixOfCompleteTurns() {
        UUID conversationId=null;
        for(int i=0;i<5;i++) {
            var claim=store.claim(UUID.randomUUID(),conversationId,"usuario-"+i);
            conversationId=claim.conversationId();
            finish(claim,"assistente-"+i);
        }
        var bounded=new ConversationContext(messages,new ConversationProperties(2,1000,256),mapper);
        var window=bounded.before(conversationId,6);
        assertThat(window.turnsIncluded()).isEqualTo(2);
        assertThat(window.truncated()).isTrue();
        assertThat(window.items()).extracting(item->item.get("content"))
            .containsExactly("usuario-3","assistente-3","usuario-4","assistente-4");
    }
    @Test void oversizedNewestTurnIsOmittedWithoutCuttingMessagesOrMixingOlderContext() {
        var first=store.claim(UUID.randomUUID(),null,"pedido antigo"); finish(first,"resposta antiga");
        var second=store.claim(UUID.randomUUID(),first.conversationId(),"pedido recente"); finish(second,"x".repeat(1500));
        var bounded=new ConversationContext(messages,new ConversationProperties(8,1000,256),mapper);
        var window=bounded.before(first.conversationId(),3);
        assertThat(window.items()).isEmpty();
        assertThat(window.truncated()).isTrue();
    }
    @Test void longToolResultsAreSummarizedAndSavedIdsSurvive() {
        var id=UUID.randomUUID();
        var bounded=new ConversationContext(messages,new ConversationProperties(8,1000,512),mapper);
        var summary=bounded.summarizeTools(List.of(new ToolRegistry.Result("createTask",true,"ok",
            Map.of("id",id.toString(),"description","x".repeat(10000)))));
        assertThat(summary.length()).isLessThanOrEqualTo(512);
        assertThat(summary).contains(id.toString()).contains("dataOmitted");
        assertThat(mapper.readTree(summary).isObject()).isTrue();
    }
    @Test void oneActiveRequestPerConversationDoesNotBlockAnotherConversation() {
        var first=store.claim(UUID.randomUUID(),null,"pedido");
        assertThatThrownBy(()->store.claim(UUID.randomUUID(),first.conversationId(),"outro pedido"))
            .isInstanceOf(IllegalStateException.class);
        var unrelated=store.claim(UUID.randomUUID(),null,"outra conversa");
        finish(unrelated,"ok"); finish(first,"ok");
        var next=store.claim(UUID.randomUUID(),first.conversationId(),"continua");
        assertThat(next.turnIndex()).isEqualTo(2);
        finish(next,"ok");
    }
    @Test void competingClaimsAreSerializedByTheDatabase() throws Exception {
        var first=store.claim(UUID.randomUUID(),null,"inicio"); finish(first,"ok");
        var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            Callable<Boolean> claim=()->{
                start.await();
                try { store.claim(UUID.randomUUID(),first.conversationId(),"concorrente"); return true; }
                catch(IllegalStateException ex) { return false; }
            };
            var one=executor.submit(claim); var two=executor.submit(claim); start.countDown();
            assertThat(List.of(one.get(10,TimeUnit.SECONDS),two.get(10,TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(true,false);
        }
    }
    @Test void failedTurnRemainsInHistoryAndReleasesConversation() throws Exception {
        var failing=new LlmGateway() {
            public String provider(){ return "scripted"; }
            public String model(){ return "test"; }
            public Reply respond(String instructions,List<Map<String,Object>> input,List<Map<String,Object>> tools) {
                throw new LlmUnavailableException("Falha controlada.");
            }
        };
        var first=service(failing,context).respond(UUID.randomUUID(),"Meu pedido anterior");
        assertThat(first.status()).isEqualTo("FAILED");
        var gateway=new RecordingGateway(List.of("Vamos continuar."));
        var next=service(gateway,context).respond(UUID.randomUUID(),first.conversationId(),"Tente novamente");
        assertThat(next.status()).isEqualTo("COMPLETED");
        assertThat(gateway.inputs.getFirst().toString()).contains("Meu pedido anterior").contains("Falha controlada");
    }
    AssistantService service(LlmGateway gateway,ConversationContext selectedContext) throws Exception {
        return new AssistantService(gateway,tools,new AiProperties("simulated","test","low","",4,2048,30000,30),
            store,mapper,selectedContext);
    }
    void finish(AssistantRequestStore.Claim claim,String text) {
        var conversation=conversations.findById(claim.conversationId()).orElseThrow();
        store.finish(new AssistantResult(conversation.activeRequestId,claim.conversationId(),"test","test","COMPLETED",text,
            List.of(),new LlmGateway.Usage(0,0,0)));
    }
    static class RecordingGateway implements LlmGateway {
        final List<String> replies;
        final List<List<Map<String,Object>>> inputs=new ArrayList<>();
        RecordingGateway(List<String> replies){this.replies=replies;}
        public String provider(){return "scripted";}
        public String model(){return "test";}
        public Reply respond(String instructions,List<Map<String,Object>> input,List<Map<String,Object>> tools) {
            inputs.add(List.copyOf(input));
            return new Reply(List.of(),List.of(),replies.get(inputs.size()-1),new Usage(0,0,0));
        }
    }
}
