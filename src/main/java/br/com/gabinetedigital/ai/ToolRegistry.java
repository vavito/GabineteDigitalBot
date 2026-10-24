package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.approval.ApprovalService;
import br.com.gabinetedigital.business.*;
import br.com.gabinetedigital.expense.*;
import br.com.gabinetedigital.task.*;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.*;

@Component
public class ToolRegistry {
    public record Result(String name, boolean success, String message, Object data) {}
    record BusinessQuery(@NotNull UUID businessId) {}
    record TaskQuery(@NotNull TaskStatus status) {}
    record CompleteTaskQuery(@NotNull UUID taskId) {}
    record ResolveBusinessQuery(@NotBlank @Size(max=120) String reference,FinancialContext financialContext) {}
    private final ObjectMapper mapper;
    private final Validator validator;
    private final BusinessService businesses;
    private final ExpenseRepository expenses;
    private final ExpenseService expenseService;
    private final TaskRepository tasks;
    private final TaskService taskService;
    private final ApprovalService approvals;
    private final ActionPolicyCatalog policies;
    private final List<Map<String,Object>> definitions;
    private final Map<String,Set<String>> fields = new LinkedHashMap<>();

    @SuppressWarnings("unchecked")
    public ToolRegistry(ObjectMapper mapper, Validator validator, BusinessService businesses,
                        ExpenseRepository expenses, ExpenseService expenseService,
                        TaskRepository tasks, TaskService taskService, ActionPolicyCatalog policies,
                        ApprovalService approvals) throws Exception {
        this.mapper=mapper; this.validator=validator; this.businesses=businesses;
        this.expenses=expenses; this.expenseService=expenseService; this.tasks=tasks; this.taskService=taskService;
        this.policies=policies; this.approvals=approvals;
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
    /** Direct API calls have no verified Telegram identity and therefore receive no approval tools. */
    public List<Map<String,Object>> definitions() { return definitions(0); }
    public List<Map<String,Object>> definitions(long userId) {
        if (userId > 0) return definitions;
        return definitions.stream().filter(definition -> policies.require((String)definition.get("name")).autonomy()
            != ActionAutonomy.REQUIRES_APPROVAL).toList();
    }
    public boolean isWrite(String name) {
        return policies.find(name).map(policy -> policy.autonomy()!=ActionAutonomy.READ_ONLY).orElse(false);
    }
    public ActionAutonomy autonomy(String name) { return policies.require(name).autonomy(); }

    public Result execute(UUID requestId, LlmGateway.ToolCall call) {
        return execute(requestId, call, 0);
    }

    public Result execute(UUID requestId, LlmGateway.ToolCall call, long userId) {
        if (!fields.containsKey(call.name())) return failure(call.name(),"Ferramenta nao permitida.");
        var policy=policies.require(call.name());
        try {
            if (call.arguments().length()>12000) return failure(call.name(),"Argumentos excedem o limite.");
            JsonNode args=mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(call.arguments());
            if (!args.isObject()) return failure(call.name(),"Argumentos devem ser um objeto JSON.");
            var actual=new HashSet<String>(); args.propertyNames().forEach(actual::add);
            if (!actual.equals(fields.get(call.name())))
                return failure(call.name(),"Campos ausentes ou nao permitidos. Solicite os dados necessarios.");
            if (policy.autonomy()==ActionAutonomy.REQUIRES_APPROVAL) {
                if (userId <= 0) return failure(call.name(),"Esta acao exige confirmação do usuario Telegram autorizado.");
                var query=validated(args,CompleteTaskQuery.class);
                var task=tasks.findById(query.taskId()).orElseThrow();
                if (task.status!=TaskStatus.PENDING)
                    return failure(call.name(),"A tarefa nao esta pendente e nao foi proposta para conclusao.");
                if (call.callId()==null || call.callId().isBlank())
                    return failure(call.name(),"Identificador da proposta invalido.");
                UUID actionId=UUID.nameUUIDFromBytes((requestId+":"+call.callId()).getBytes(StandardCharsets.UTF_8));
                String parameters=mapper.writeValueAsString(Map.of("taskId",query.taskId().toString()));
                var pending=approvals.propose(actionId,requestId,userId,call.name(),parameters);
                return new Result(call.name(),true,"Aguardando sua confirmacao no Telegram.",
                    Map.of("pendingActionId",pending.id().toString(),"expiresAt",pending.expiresAt().toString()));
            }
            // A stable ID is assigned by the backend, never supplied by the model.
            var operationId=UUID.nameUUIDFromBytes((requestId+":"+call.name()).getBytes(StandardCharsets.UTF_8));
            Object result=switch(call.name()) {
                case "registerExpense" -> {
                    var object=(tools.jackson.databind.node.ObjectNode)args.deepCopy();
                    object.put("requestId",operationId.toString());
                    var dto=validated(object,CreateExpense.class);
                    yield expenseService.create(dto);
                }
                case "createTask" -> {
                    var object=(tools.jackson.databind.node.ObjectNode)args.deepCopy();
                    object.put("requestId",operationId.toString());
                    yield taskService.create(validated(object,CreateTask.class));
                }
                case "listBusinesses" -> businesses.list(0);
                case "resolveBusiness" -> {
                    var query=validated(args,ResolveBusinessQuery.class);
                    yield businesses.resolve(query.reference(),query.financialContext());
                }
                case "listTasks" -> tasks.findByStatus(validated(args,TaskQuery.class).status(),PageRequest.of(0,50,Sort.by("id"))).getContent();
                case "listExpenses" -> expenses.findByBusinessId(validated(args,BusinessQuery.class).businessId(),
                    PageRequest.of(0,50,Sort.by("occurredOn").descending().and(Sort.by("id")))).getContent();
                default -> throw new IllegalArgumentException("Ferramenta nao permitida.");
            };
            if(result instanceof BusinessResolution resolution)
                return new Result(call.name(),resolution.status()==BusinessResolution.Status.RESOLVED,resolution.explanation(),resolution);
            return new Result(call.name(),true,isWrite(call.name())?"Registro salvo no banco local.":"Consulta realizada; limite de 50 registros.",result);
        } catch (NoSuchElementException ex) {
            return failure(call.name(),"Negocio ou registro nao encontrado. Consulte os negocios e esclareca a referencia.");
        } catch (org.springframework.dao.DataIntegrityViolationException | IllegalStateException ex) {
            return failure(call.name(),"Conflito no registro. Nao repetir com outro identificador sem verificar os dados.");
        } catch (Exception ex) {
            return failure(call.name(),"Argumentos invalidos ou operacao indisponivel. Confira os dados antes de tentar novamente.");
        }
    }
    private <T> T validated(JsonNode node,Class<T> type) {
        var value=mapper.treeToValue(node,type);
        if (!validator.validate(value).isEmpty()) throw new IllegalArgumentException("Campos invalidos.");
        return value;
    }
    private Result failure(String name,String message) { return new Result(name,false,message,null); }
}
