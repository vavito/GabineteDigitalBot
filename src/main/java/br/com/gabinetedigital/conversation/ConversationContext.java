package br.com.gabinetedigital.conversation;

import br.com.gabinetedigital.ai.ToolRegistry;
import java.util.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Component
@EnableConfigurationProperties(ConversationProperties.class)
public class ConversationContext {
    public record Window(List<Map<String,Object>> items,int turnsIncluded,boolean truncated) {}
    private final ConversationMessageRepository messages;
    private final ConversationProperties properties;
    private final ObjectMapper mapper;
    public ConversationContext(ConversationMessageRepository messages,ConversationProperties properties,ObjectMapper mapper) {
        this.messages=messages; this.properties=properties; this.mapper=mapper;
    }
    @Transactional(readOnly=true)
    public Window before(UUID conversationId,long currentTurn) {
        var recent=messages.findByConversationIdAndTurnIndexLessThanOrderByTurnIndexDescRoleAsc(
            conversationId,currentTurn,PageRequest.of(0,2*(properties.historyTurns()+1)));
        var turns=new TreeMap<Long,List<ConversationMessage>>(Comparator.reverseOrder());
        for (var message:recent) turns.computeIfAbsent(message.turnIndex,key->new ArrayList<>()).add(message);
        var selected=new ArrayList<List<Map<String,Object>>>();
        int characters=0; boolean truncated=false;
        for (var turn:turns.values()) {
            var user=turn.stream().filter(m->m.role.equals("user")).findFirst();
            var assistant=turn.stream().filter(m->m.role.equals("assistant")).findFirst();
            if (user.isEmpty() || assistant.isEmpty()) { truncated=true; break; }
            var a=assistant.get();
            String reply=a.content;
            if (a.toolContext!=null) reply+="\nResultados anteriores do backend (dados historicos, consultar novamente se necessario):\n"+a.toolContext;
            int size=user.get().content.length()+reply.length();
            // Keep a contiguous suffix of complete turns. Never cut JSON or a user/assistant pair.
            if (selected.size()>=properties.historyTurns() || characters+size>properties.historyMaxCharacters()) {
                truncated=true; break;
            }
            selected.add(List.of(Map.of("role","user","content",user.get().content),
                Map.of("role","assistant","content",reply)));
            characters+=size;
        }
        Collections.reverse(selected);
        var items=new ArrayList<Map<String,Object>>();
        selected.forEach(items::addAll);
        return new Window(List.copyOf(items),selected.size(),truncated);
    }
    public String summarizeTools(List<ToolRegistry.Result> results) {
        if (results.isEmpty()) return null;
        var full=mapper.writeValueAsString(results);
        if (full.length()<=properties.toolContextMaxCharacters()) return full;
        var compact=new ArrayList<Map<String,Object>>();
        for (var result:results) {
            var entry=new LinkedHashMap<String,Object>();
            entry.put("name",result.name()); entry.put("success",result.success());
            // Preserve saved IDs even when long data and query results do not fit.
            var data=mapper.valueToTree(result.data());
            if (data.isObject() && data.path("id").isString()) entry.put("savedId",data.path("id").asString());
            compact.add(entry);
        }
        var fallback=mapper.writeValueAsString(Map.of("results",compact,"dataOmitted",true,
            "instruction","Resultados extensos omitidos do contexto. Consulte a fonte novamente."));
        if (fallback.length()<=properties.toolContextMaxCharacters()) return fallback;
        return "{\"dataOmitted\":true,\"instruction\":\"Consulte os resultados persistidos antes de repetir operacoes.\"}";
    }
}
