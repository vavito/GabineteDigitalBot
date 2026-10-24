package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.business.*;
import br.com.gabinetedigital.expense.ExpenseRepository;
import br.com.gabinetedigital.task.TaskRepository;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class AssistantTests {
    @Autowired AssistantService assistant;
    @Autowired ToolRegistry tools;
    @Autowired AssistantRequestStore store;
    @Autowired ExpenseRepository expenses;
    @Autowired TaskRepository tasks;
    @Autowired BusinessRepository businesses;
    @Autowired ObjectMapper mapper;
    @Autowired br.com.gabinetedigital.conversation.ConversationContext context;
    @Autowired br.com.gabinetedigital.business.BusinessService businessService;

    UUID business() {
        var id=UUID.randomUUID();
        businesses.saveAndFlush(new Business(id,"Teste IA "+id,FinancialContext.BUSINESS));
        return id;
    }
    String expense(UUID business,String amount) {
        return """
            {"businessId":"%s","amount":%s,"currency":"BRL","occurredOn":"2026-10-23",
             "category":"Material","description":"Cimento","payer":"Titular"}
            """.formatted(business,amount);
    }
    @Test void simulatedFlowWritesAndReplaysWithoutDuplicates() {
        var id=UUID.randomUUID(); var message="despesa "+expense(business(),"850.00");
        long before=expenses.count();
        var first=assistant.respond(id,message);
        var second=assistant.respond(id,message);
        assertThat(first.status()).isEqualTo("COMPLETED");
        assertThat(first.provider()).isEqualTo("simulated");
        assertThat(first.toolResults()).hasSize(1);
        assertThat(first.toolResults().getFirst().success()).isTrue();
        assertThat(expenses.count()).isEqualTo(before+1);
        assertThat(mapper.writeValueAsString(second)).isEqualTo(mapper.writeValueAsString(first));
        assertThatThrownBy(()->assistant.respond(id,"outra mensagem")).isInstanceOf(IllegalStateException.class);
        assertThat(first.usage().inputTokens()).isZero();
    }
    @Test void validatesToolsWithoutTrustingModelArguments() {
        long before=expenses.count();
        var invalid=assistant.respond(UUID.randomUUID(),"despesa "+expense(business(),"-10.00"));
        assertThat(invalid.toolResults().getFirst().success()).isFalse();
        assertThat(expenses.count()).isEqualTo(before);
        var missing=assistant.respond(UUID.randomUUID(),"despesa {\"amount\":100}");
        assertThat(missing.toolResults().getFirst().message()).contains("Campos ausentes");
        var unknown=tools.execute(UUID.randomUUID(),new LlmGateway.ToolCall("x","sendEmail","{}"));
        assertThat(unknown.success()).isFalse();
        var extra=tools.execute(UUID.randomUUID(),new LlmGateway.ToolCall("x","listBusinesses","{\"sql\":\"delete\"}"));
        assertThat(extra.success()).isFalse();
    }
    @Test void preservesFinancialPrecisionInArgumentsAndCachedResults() {
        var id=UUID.randomUUID();
        var message="despesa "+expense(business(),"12345678901234567.89");
        var first=assistant.respond(id,message);
        assertThat(first.toolResults().getFirst().success()).isTrue();
        var replay=assistant.respond(id,message);
        assertThat(mapper.writeValueAsString(first)).contains("12345678901234567.89");
        assertThat(mapper.writeValueAsString(replay)).contains("12345678901234567.89");
    }
    @Test void simulatedTaskCanBeCreatedAndQueried() {
        long before=tasks.count();
        var result=assistant.respond(UUID.randomUUID(),"""
            tarefa {"businessId":null,"description":"Conferir comprovante","priority":"HIGH","dueAt":null}
            """);
        assertThat(result.toolResults().getFirst().success()).isTrue();
        assertThat(tasks.count()).isEqualTo(before+1);
        var query=assistant.respond(UUID.randomUUID(),"tarefas");
        assertThat(query.toolResults().getFirst().success()).isTrue();
        assertThat(query.text()).contains("Conferir comprovante");
    }
    @Test void incompleteSimulatedMessageDoesNotWrite() {
        long before=expenses.count();
        var result=assistant.respond(UUID.randomUUID(),"Paguei um material, mas nao sei o valor");
        assertThat(result.toolResults()).isEmpty();
        assertThat(result.text()).contains("Modo simulado").contains("Nenhum registro foi criado");
        assertThat(expenses.count()).isEqualTo(before);
    }
    @Test void failureAfterWriteIsCachedAndDoesNotUndoOrRepeatTheWrite() throws Exception {
        var id=UUID.randomUUID(); var args=expense(business(),"123.45");
        var gateway=new ScriptedGateway(List.of(reply(new LlmGateway.ToolCall("c1","registerExpense",args))),true);
        var service=service(gateway,4);
        long before=expenses.count();
        var failed=service.respond(id,"registre uma despesa");
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.toolResults().getFirst().success()).isTrue();
        assertThat(expenses.count()).isEqualTo(before+1);
        assertThat(service.respond(id,"registre uma despesa").status()).isEqualTo("FAILED");
        assertThat(gateway.calls).isEqualTo(2);
        assertThat(expenses.count()).isEqualTo(before+1);
    }
    @Test void blocksSecondWriteAndPreservesContinuationItems() throws Exception {
        var business=business(); long before=expenses.count();
        var first=reply(new LlmGateway.ToolCall("c1","registerExpense",expense(business,"100.00")),
            new LlmGateway.ToolCall("c2","registerExpense",expense(business,"200.00")));
        var gateway=new ScriptedGateway(List.of(first,
            new LlmGateway.Reply(List.of(),List.of(),"Primeiro registro salvo; segundo bloqueado.",new LlmGateway.Usage(20,10,3))),false);
        var result=service(gateway,4).respond(UUID.randomUUID(),"duas despesas");
        assertThat(expenses.count()).isEqualTo(before+1);
        assertThat(result.toolResults()).extracting(ToolRegistry.Result::success).containsExactly(true,false);
        assertThat(gateway.lastInput).anyMatch(item->"reasoning".equals(item.get("type")));
        assertThat(gateway.lastInput).filteredOn(item->"function_call_output".equals(item.get("type"))).hasSize(2);
        assertThat(result.usage()).isEqualTo(new LlmGateway.Usage(30,15,5));
    }
    @Test void stopsAtConfiguredCallLimit() throws Exception {
        var gateway=new ScriptedGateway(List.of(reply(new LlmGateway.ToolCall("c1","listBusinesses","{}"))),false);
        var result=service(gateway,1).respond(UUID.randomUUID(),"liste os negocios");
        assertThat(result.status()).isEqualTo("LIMITED");
        assertThat(gateway.calls).isEqualTo(1);
    }
    @Test void failedToolCannotBePresentedAsSuccessfulByModel() throws Exception {
        var gateway=new ScriptedGateway(List.of(reply(new LlmGateway.ToolCall("c1","registerExpense","{}")),
            new LlmGateway.Reply(List.of(),List.of(),"Salvei tudo com sucesso!",new LlmGateway.Usage(1,1,0))),false);
        var result=service(gateway,4).respond(UUID.randomUUID(),"despesa incompleta");
        assertThat(result.toolResults().getFirst().success()).isFalse();
        assertThat(result.text()).contains("Campos ausentes").doesNotContain("Salvei tudo");
    }
    @Test void stopsBeforeToolExecutionWhenTokenBudgetExceeded() throws Exception {
        var gateway=new ScriptedGateway(List.of(new LlmGateway.Reply(List.of(),
            List.of(new LlmGateway.ToolCall("c1","registerExpense",expense(business(),"10"))),"",
            new LlmGateway.Usage(40000,50,20))),false);
        long before=expenses.count();
        var result=service(gateway,4).respond(UUID.randomUUID(),"registre despesa");
        assertThat(result.status()).isEqualTo("LIMITED");
        assertThat(result.toolResults()).isEmpty();
        assertThat(expenses.count()).isEqualTo(before);
    }
    @Test void ambiguityBlocksWritesEvenAfterAnotherResolutionUntilUserReplies() throws Exception {
        var one=business();var two=business();var alias="Ambiguo "+UUID.randomUUID();
        businessService.addAlias(one,alias);businessService.addAlias(two,alias);
        var taskArgs="""
            {"businessId":"%s","description":"Tarefa de escolha","priority":"HIGH","dueAt":null}
            """.formatted(one);
        var ambiguousQuery=new LinkedHashMap<String,Object>();
        ambiguousQuery.put("reference",alias);ambiguousQuery.put("financialContext",null);
        var ambiguousArgs=mapper.writeValueAsString(ambiguousQuery);
        var exactQuery=new LinkedHashMap<String,Object>();
        exactQuery.put("reference",one.toString());exactQuery.put("financialContext",null);
        var exactArgs=mapper.writeValueAsString(exactQuery);
        var gateway=new ScriptedGateway(List.of(
            reply(new LlmGateway.ToolCall("w1","createTask",taskArgs),new LlmGateway.ToolCall("r1","resolveBusiness",ambiguousArgs)),
            reply(new LlmGateway.ToolCall("r2","resolveBusiness",exactArgs),new LlmGateway.ToolCall("w2","createTask",taskArgs)),
            new LlmGateway.Reply(List.of(),List.of(),"Escolha um negocio.",new LlmGateway.Usage(1,1,0)),
            reply(new LlmGateway.ToolCall("r3","resolveBusiness",exactArgs),new LlmGateway.ToolCall("w3","createTask",taskArgs)),
            new LlmGateway.Reply(List.of(),List.of(),"Registrado.",new LlmGateway.Usage(1,1,0))),false);
        var service=service(gateway,4);long before=tasks.count();
        var first=service.respond(UUID.randomUUID(),"Crie no negocio ambiguo");
        assertThat(first.toolResults()).extracting(ToolRegistry.Result::success).containsExactly(false,false,true,false);
        assertThat(first.text()).contains("mais de um").contains("precisa ser esclarecida");
        assertThat(tasks.count()).isEqualTo(before);
        var second=service.respond(UUID.randomUUID(),first.conversationId(),"Use o negocio de identificador "+one);
        assertThat(second.toolResults()).extracting(ToolRegistry.Result::success).containsExactly(true,true);
        assertThat(tasks.count()).isEqualTo(before+1);
    }
    @Test void simulatedResolutionFindsAliasWithoutInventingFinancialContext() {
        var one=business();var alias="Alias "+UUID.randomUUID();businessService.addAlias(one,alias);
        var result=assistant.respond(UUID.randomUUID(),"resolver "+alias);
        assertThat(result.toolResults().getFirst().success()).isTrue();
        assertThat(mapper.writeValueAsString(result)).contains(one.toString()).contains("RESOLVED");
    }
    AssistantService service(LlmGateway gateway,int maxCalls) throws Exception {
        return new AssistantService(gateway,tools,new AiProperties("simulated","test","low","",maxCalls,2048,30000,30),store,mapper,context);
    }
    LlmGateway.Reply reply(LlmGateway.ToolCall... calls) {
        var items=new ArrayList<Map<String,Object>>();
        items.add(Map.of("type","reasoning","id","r1","encrypted_content","opaque-test"));
        for (var call:calls) items.add(Map.of("type","function_call","call_id",call.callId(),"name",call.name(),"arguments",call.arguments()));
        return new LlmGateway.Reply(items,List.of(calls),"",new LlmGateway.Usage(10,5,2));
    }
    static class ScriptedGateway implements LlmGateway {
        final List<Reply> replies; final boolean fail; int calls;
        List<Map<String,Object>> lastInput;
        ScriptedGateway(List<Reply> replies,boolean fail) { this.replies=replies; this.fail=fail; }
        public String provider() { return "scripted"; }
        public String model() { return "test"; }
        public Reply respond(String instructions,List<Map<String,Object>> input,List<Map<String,Object>> tools) {
            lastInput=input; int index=calls++;
            if(index>=replies.size() && fail) throw new LlmUnavailableException("Falha simulada.");
            return replies.get(Math.min(index,replies.size()-1));
        }
    }
}
