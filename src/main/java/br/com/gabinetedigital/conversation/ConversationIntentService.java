package br.com.gabinetedigital.conversation;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Short-lived operational state, isolated by conversation. Never stores raw attachments or reasoning. */
@Service
public class ConversationIntentService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public ConversationIntentService(JdbcTemplate jdbc, ObjectMapper mapper) { this.jdbc=jdbc; this.mapper=mapper; }

    public Optional<String> current(UUID conversationId) {
        var rows=jdbc.query("select state_json,source_request_id from conversation_intents where conversation_id = ? and expires_at > ?",
            (rs,row)->Map.entry(rs.getString(1),rs.getObject(2,UUID.class)),conversationId,Timestamp.from(Instant.now()));
        if(rows.isEmpty()) return Optional.empty();
        var state=rows.getFirst();
        var outcomes=jdbc.query("select action_name,status,expires_at from pending_actions where source_request_id=? order by created_at limit 8",
            (rs,row)->Map.of("action",rs.getString(1),"status",
                "PENDING".equals(rs.getString(2)) && !rs.getTimestamp(3).toInstant().isAfter(Instant.now()) ? "EXPIRED" : rs.getString(2)),state.getValue());
        return Optional.of(mapper.writeValueAsString(Map.of("intent",mapper.readTree(state.getKey()),"authoritativeApprovalOutcomes",outcomes)));
    }

    @Transactional
    public Map<String,Object> remember(UUID conversationId, UUID requestId, JsonNode state) {
        Objects.requireNonNull(conversationId);
        if (!state.isObject() || state.size()!=4 || !state.has("objective") || !state.has("status")
            || !state.has("facts") || !state.has("missingFields")) throw new IllegalArgumentException("Estado de pedido inválido.");
        String objective=state.path("objective").asString("");
        String status=state.path("status").asString("");
        if (objective.isBlank() || objective.length()>300 || !Set.of("WAITING","DONE","CANCELLED").contains(status)
            || !state.path("facts").isArray() || state.path("facts").size()>16
            || !state.path("missingFields").isArray() || state.path("missingFields").size()>8)
            throw new IllegalArgumentException("Estado de pedido fora dos limites.");
        for (var fact:state.path("facts")) {
            if (!fact.isObject() || fact.size()!=2 || !fact.path("key").isString() || !fact.path("value").isString()
                || fact.path("key").asString().length()>80 || fact.path("value").asString().length()>500)
                throw new IllegalArgumentException("Fato operacional inválido.");
        }
        for (var field:state.path("missingFields"))
            if (!field.isString() || field.asString().length()>120) throw new IllegalArgumentException("Campo pendente inválido.");
        String json=mapper.writeValueAsString(state);
        Instant now=Instant.now(), expiry=now.plus(Duration.ofHours(24));
        // AssistantRequestStore holds an exclusive active-request guard for this conversation.
        int changed=jdbc.update("update conversation_intents set state_json=?, source_request_id=?, updated_at=?, expires_at=? where conversation_id=?",
            json,requestId,Timestamp.from(now),Timestamp.from(expiry),conversationId);
        if(changed==0) jdbc.update("insert into conversation_intents (conversation_id,state_json,source_request_id,updated_at,expires_at) values (?,?,?,?,?)",
            conversationId,json,requestId,Timestamp.from(now),Timestamp.from(expiry));
        return Map.of("status",status,"contextSaved",true);
    }

    @Scheduled(fixedDelay=3600000)
    public void purgeExpired() { jdbc.update("delete from conversation_intents where expires_at <= ?",Timestamp.from(Instant.now())); }
}
