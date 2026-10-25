package br.com.gabinetedigital.ai;

import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** Deterministic development protocol, deliberately not a natural-language model. */
public final class SimulatedLlmGateway implements LlmGateway {
    private final ObjectMapper mapper;
    public SimulatedLlmGateway(ObjectMapper mapper) { this.mapper=mapper; }
    @Override public String provider() { return "simulated"; }
    @Override public String model() { return "simulated-v1"; }
    @Override public Reply respond(String instructions, List<Map<String,Object>> input, List<Map<String,Object>> tools) {
        var last=input.getLast();
        if ("function_call_output".equals(last.get("type")))
            return text("Resultado da ferramenta (modo simulado): " + last.get("output"));
        var text=String.valueOf(last.get("content")).strip();
        if (text.equalsIgnoreCase("negocios")) return call("listBusinesses", "{}");
        if (text.equalsIgnoreCase("tarefas")) return call("listTasks", "{\"status\":\"PENDING\"}");
        if (text.startsWith("concluir ")) return call("completeTask",
            mapper.writeValueAsString(Map.of("taskId",text.substring(9).strip())));
        if (text.startsWith("resolver ")) {
            var args=new LinkedHashMap<String,Object>();
            args.put("reference",text.substring(9).strip()); args.put("financialContext",null);
            return call("resolveBusiness",mapper.writeValueAsString(args));
        }
        if (text.startsWith("despesa ")) return call("registerExpense", text.substring(8).strip());
        if (text.startsWith("tarefa ")) return call("createTask", text.substring(7).strip());
        if (text.startsWith("despesas ")) return call("listExpenses",
            mapper.writeValueAsString(Map.of("businessId",text.substring(9).strip())));
        if (text.startsWith("complemento ")) return complement(input,text.substring(12).strip());
        return text("Modo simulado: use negocios, resolver REFERENCIA, tarefas, concluir UUID, despesas UUID, despesa {JSON}, tarefa {JSON} ou complemento {JSON}. "
            + "Para interpretar linguagem natural, configure o provedor openai. Nenhum registro foi criado.");
    }
    private Reply complement(List<Map<String,Object>> input,String extra) {
        try {
            tools.jackson.databind.node.ObjectNode pending=null;
            String tool=null; boolean saved=false;
            for (int i=0;i<input.size()-1;i++) {
                var item=input.get(i);
                var content=String.valueOf(item.get("content")).strip();
                if ("user".equals(item.get("role"))) {
                    if (content.startsWith("despesa ") || content.startsWith("tarefa ")) {
                        int offset=content.startsWith("despesa ")?8:7;
                        var node=mapper.reader().with(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                            .readTree(content.substring(offset));
                        if (!node.isObject()) return text("O pedido anterior nao contem um objeto JSON valido.");
                        pending=(tools.jackson.databind.node.ObjectNode)node;
                        tool=offset==8?"registerExpense":"createTask";
                        saved=false;
                    } else if (pending!=null && content.startsWith("complemento ")) {
                        merge(pending,content.substring(12));
                    }
                } else if ("assistant".equals(item.get("role")) && (content.contains("Despesa registrada")
                    || content.contains("Tarefa criada no Google Tasks"))) {
                    saved=true;
                }
            }
            if (pending==null) return text("Nao encontrei pedido estruturado no historico desta conversa. Reenvie o pedido completo.");
            if (saved) return text("O pedido anterior ja foi salvo. Nenhum novo registro foi criado. Envie um novo pedido completo para outro lancamento.");
            merge(pending,extra);
            return call(tool,mapper.writeValueAsString(pending));
        } catch (RuntimeException ex) { return text("Complemento invalido: use um objeto JSON com os campos que faltam."); }
    }
    private void merge(tools.jackson.databind.node.ObjectNode target,String json) {
        tools.jackson.databind.JsonNode source=mapper.reader()
            .with(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(json);
        if (!source.isObject()) throw new IllegalArgumentException("Objeto esperado.");
        for (var property:source.properties()) target.set(property.getKey(),property.getValue());
    }
    private Reply text(String text) {
        return new Reply(List.of(Map.of("role","assistant","content",text)),List.of(),text,new Usage(0,0,0));
    }
    private Reply call(String name,String args) {
        var id="sim_"+UUID.randomUUID();
        return new Reply(List.of(Map.of("type","function_call","call_id",id,"name",name,"arguments",args)),
            List.of(new ToolCall(id,name,args)),"",new Usage(0,0,0));
    }
}
