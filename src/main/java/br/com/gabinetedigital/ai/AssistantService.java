package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.business.BusinessView;
import br.com.gabinetedigital.conversation.ConversationContext;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.core.io.ClassPathResource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class AssistantService {
    private final LlmGateway gateway;
    private final ToolRegistry tools;
    private final AiProperties properties;
    private final AssistantRequestStore store;
    private final ObjectMapper mapper;
    private final ConversationContext context;
    private final AiUsageService usageMetrics;
    private final String instructions;
    @Autowired
    public AssistantService(LlmGateway gateway,ToolRegistry tools,AiProperties properties,
                            AssistantRequestStore store,ObjectMapper mapper,ConversationContext context,
                            AiUsageService usageMetrics) throws Exception {
        this.gateway=gateway; this.tools=tools; this.properties=properties; this.store=store; this.mapper=mapper;
        this.context=context; this.usageMetrics=usageMetrics;
        instructions=new ClassPathResource("ai/instructions-v1.txt").getContentAsString(StandardCharsets.UTF_8);
    }
    /** Compatibility constructor for isolated orchestration tests without persistence wiring. */
    public AssistantService(LlmGateway gateway,ToolRegistry tools,AiProperties properties,
                            AssistantRequestStore store,ObjectMapper mapper,ConversationContext context) throws Exception {
        this(gateway,tools,properties,store,mapper,context,null);
    }
    public AssistantResult respond(UUID id,String message) {
        return respond(id,null,0,message);
    }
    public AssistantResult respond(UUID id,UUID conversationId,String message) {
        return respond(id,conversationId,0,message);
    }
    public AssistantResult respond(UUID id,UUID conversationId,long authorizedTelegramUserId,String message) {
        var claim=store.claim(id,conversationId,message);
        return respond(id, conversationId, authorizedTelegramUserId, message, claim, gateway);
    }
    /** Processes ephemeral input while persisting only the supplied safe history marker. */
    public AssistantResult respondTransient(UUID id, UUID conversationId, long authorizedTelegramUserId,
                                             String message, String persistedUserMarker, String idempotencyKey,
                                             LlmGateway requestGateway) {
        Objects.requireNonNull(requestGateway, "requestGateway");
        var claim=store.claimTransient(id,conversationId,message,persistedUserMarker,idempotencyKey);
        return respond(id, conversationId, authorizedTelegramUserId, message, claim, requestGateway);
    }
    private AssistantResult respond(UUID id, UUID conversationId, long authorizedTelegramUserId, String message,
                                    AssistantRequestStore.Claim claim, LlmGateway requestGateway) {
        if (claim.cached().isPresent()) return claim.cached().get();
        long requestStarted=System.nanoTime();
        var input=new ArrayList<Map<String,Object>>();
        var results=new ArrayList<ToolRegistry.Result>();
        long in=0,out=0,reasoning=0;
        int callIndex=0;
        var estimatedCost=BigDecimal.ZERO;
        var status="LIMITED";
        var text="Limite de processamento atingido. Confira os resultados das ferramentas antes de repetir uma operacao.";
        int writeCount=0;
        boolean businessUnresolved=false;
        UUID createdBusinessId=null;
        var usedCallIds=new HashSet<String>();
        var availableTools=tools.definitions(authorizedTelegramUserId);
        try {
            var window=context.before(claim.conversationId(),claim.turnIndex());
            input.addAll(window.items());
            input.add(Map.of("role","user","content",message));
            var prompt=instructions+"\nData e hora atuais: "+ZonedDateTime.now(ZoneId.of("America/Sao_Paulo"));
            if (window.truncated()) prompt+="\nParte do historico ficou fora da janela. Nao presuma dados ausentes; pergunte ou consulte ferramentas.";
            for (int iteration=0; iteration<properties.maxCalls(); iteration++) {
                long remainingTokens=properties.maxTotalTokens()-in-out;
                if (remainingTokens<=0) break;
                int outputLimit=(int)Math.min(properties.maxOutputTokens(),remainingTokens);
                AiUsageService.CallReservation reservation=null;
                if (usageMetrics!=null) reservation=usageMetrics.beginCall(id,callIndex,requestGateway.provider(),requestGateway.model(),
                    properties.effort(),estimateInputTokenUpperBound(prompt,input,availableTools),outputLimit);
                long callStarted=System.nanoTime();
                LlmGateway.Reply reply;
                try {
                    reply=requestGateway.respond(prompt,List.copyOf(input),availableTools,outputLimit);
                } catch (RuntimeException ex) {
                    if (reservation!=null) usageMetrics.failedCall(reservation.id(),TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-callStarted));
                    throw ex;
                }
                callIndex++;
                if (reservation!=null) estimatedCost=estimatedCost.add(usageMetrics.completeCall(reservation.id(),reply.usage(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-callStarted)));
                in+=reply.usage().inputTokens(); out+=reply.usage().outputTokens(); reasoning+=reply.usage().reasoningTokens();
                // Output usage already includes reasoning; do not count it twice.
                if (in+out>properties.maxTotalTokens()) break;
                if (reply.calls().isEmpty()) {
                    if (reply.text().isBlank()) throw new LlmUnavailableException("A IA nao produziu uma resposta utilizavel.");
                    // Never delegate confirmation of a write or failure to generated prose.
                    if (results.stream().anyMatch(r -> tools.isWrite(r.name()) || !r.success()))
                        text=AssistantToolResultFormatter.format(results);
                    else text=reply.text();
                    status="COMPLETED"; break;
                }
                if (reply.calls().size()>8) throw new LlmUnavailableException("Quantidade de ferramentas excede o limite.");
                // Preserve all provider items, including opaque reasoning, before adding tool outputs.
                input.addAll(reply.output());
                // Resolve references before any write even if a provider returns an unexpected mixed batch.
                var orderedCalls=new ArrayList<>(reply.calls());
                orderedCalls.sort(Comparator.comparing(call -> !"resolveBusiness".equals(call.name())));
                for (var call:orderedCalls) {
                    ToolRegistry.Result result;
                    if (call.callId()==null || call.callId().isBlank() || !usedCallIds.add(call.callId()))
                        throw new LlmUnavailableException("Identificador de ferramenta invalido ou repetido.");
                    boolean isWrite=tools.isWrite(call.name());
                    boolean expenseForCreatedBusiness="registerExpense".equals(call.name()) && createdBusinessId!=null
                        && usesBusinessId(call.arguments(),createdBusinessId);
                    if (isWrite && businessUnresolved && !"createBusiness".equals(call.name()) && !expenseForCreatedBusiness) {
                        result=new ToolRegistry.Result(call.name(),false,
                            "Nenhum registro realizado: a referencia do negocio precisa ser esclarecida pelo usuario em uma nova mensagem.",null);
                    } else if (isWrite && (writeCount>0 && !expenseForCreatedBusiness || writeCount>1)) {
                        result=new ToolRegistry.Result(call.name(),false,"Somente uma tentativa de escrita por mensagem e permitida.",null);
                    } else {
                        if (isWrite) writeCount++;
                        result=tools.execute(id,call,authorizedTelegramUserId);
                    }
                    if(call.name().equals("resolveBusiness") && !result.success()) businessUnresolved=true;
                    if("createBusiness".equals(call.name()) && result.success() && result.data() instanceof BusinessView business) {
                        createdBusinessId=business.id();
                        businessUnresolved=false;
                    }
                    results.add(result);
                    input.add(Map.of("type","function_call_output","call_id",call.callId(),"output",mapper.writeValueAsString(result)));
                }
            }
        } catch (MonthlyAiBudgetExceededException ex) {
            status="LIMITED"; text=ex.getMessage();
        } catch (LlmUnavailableException ex) {
            status="FAILED";
            text=ex.getMessage()+" Confira toolResults: operacoes ja salvas nao sao desfeitas.";
        } catch (RuntimeException ex) {
            status="FAILED";
            text="Falha no processamento. Confira toolResults antes de tentar outro pedido.";
        }
        var result=new AssistantResult(id,claim.conversationId(),requestGateway.provider(),requestGateway.model(),status,text,List.copyOf(results),
            new LlmGateway.Usage(in,out,reasoning),estimatedCost,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-requestStarted));
        store.finish(result);
        return result;
    }

    private boolean usesBusinessId(String arguments, UUID expected) {
        try {
            var parsed=mapper.readTree(arguments);
            return expected.toString().equalsIgnoreCase(parsed.path("businessId").asString(""));
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private long estimateInputTokenUpperBound(String prompt,List<Map<String,Object>> input,List<Map<String,Object>> tools) {
        try {
            long characters=prompt.length()+mapper.writeValueAsString(input).length()+mapper.writeValueAsString(tools).length();
            return Math.multiplyExact(characters,2L);
        } catch (Exception ex) {
            return properties.maxTotalTokens();
        }
    }
}
