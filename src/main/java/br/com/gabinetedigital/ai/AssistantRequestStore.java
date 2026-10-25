package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.conversation.*;
import br.com.gabinetedigital.integration.google.GoogleEmailRetentionPolicy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class AssistantRequestStore {
    private final AssistantRequestRepository repository;
    private final ObjectMapper mapper;
    private final ConversationRepository conversations;
    private final ConversationMessageRepository messages;
    private final ConversationContext context;
    public record Claim(UUID conversationId,long turnIndex,Optional<AssistantResult> cached) {}
    public AssistantRequestStore(AssistantRequestRepository repository,ObjectMapper mapper,
                                 ConversationRepository conversations,ConversationMessageRepository messages,
                                 ConversationContext context) {
        this.repository=repository; this.mapper=mapper; this.conversations=conversations;
        this.messages=messages; this.context=context;
    }
    /** A committed claim excludes retries/concurrent duplicates before any model call or write. */
    @Transactional
    public Claim claim(UUID id,UUID requestedConversationId,String message) {
        return claim(id, requestedConversationId, message, message, hash(message));
    }
    /** Stores only a safe marker while using transient input for this request's model call. */
    @Transactional
    public Claim claimTransient(UUID id, UUID requestedConversationId, String transientMessage,
                                String persistedMessage, String idempotencyKey) {
        if (transientMessage == null || transientMessage.isBlank() || persistedMessage == null || persistedMessage.isBlank()
            || idempotencyKey == null || idempotencyKey.isBlank())
            throw new IllegalArgumentException("Mensagem temporaria invalida.");
        return claim(id, requestedConversationId, transientMessage, persistedMessage, hash(idempotencyKey));
    }
    private Claim claim(UUID id, UUID requestedConversationId, String message, String persistedMessage, String hash) {
        var existing=repository.findById(id);
        if (existing.isPresent()) {
            var request=existing.get();
            if (!request.messageHash.equals(hash)) throw new IllegalStateException("Identificador reutilizado.");
            if (requestedConversationId!=null && !request.conversationId.equals(requestedConversationId))
                throw new IllegalStateException("Identificador pertence a outra conversa.");
            if (request.resultJson==null) throw new IllegalStateException("Pedido em processamento. Nao reenviar com outro identificador.");
            AssistantResult result=mapper.readerFor(AssistantResult.class)
                .with(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readValue(request.resultJson);
            // V2 results did not contain conversationId; preserve replay compatibility.
            if (result.conversationId()==null) result=new AssistantResult(result.requestId(),request.conversationId,
                result.provider(),result.model(),result.status(),result.text(),result.toolResults(),result.usage(),
                result.estimatedCostUsd(),result.durationMs());
            return new Claim(request.conversationId,request.turnIndex,Optional.of(result));
        }
        Conversation conversation;
        if (requestedConversationId==null) {
            conversation=conversations.saveAndFlush(new Conversation(id));
        } else {
            conversation=conversations.findLocked(requestedConversationId)
                .orElseThrow(()->new NoSuchElementException("Conversa nao encontrada."));
        }
        if (conversation.activeRequestId!=null)
            throw new ConversationBusyException();
        conversation.activeRequestId=id;
        conversation.nextTurn++;
        conversations.saveAndFlush(conversation);
        var request=new AssistantRequest(); request.id=id; request.messageHash=hash;
        request.conversationId=conversation.id; request.turnIndex=conversation.nextTurn;
        request.status="RUNNING"; request.createdAt=Instant.now();
        repository.saveAndFlush(request);
        messages.saveAndFlush(new ConversationMessage(conversation.id,id,request.turnIndex,"user",persistedMessage,null));
        return new Claim(conversation.id,request.turnIndex,Optional.empty());
    }
    @Transactional
    public void finish(AssistantResult result) {
        var request=repository.findById(result.requestId()).orElseThrow();
        var conversation=conversations.findLocked(request.conversationId).orElseThrow();
        if (!Objects.equals(conversation.activeRequestId,result.requestId())
            || !Objects.equals(result.conversationId(),request.conversationId))
            throw new IllegalStateException("Pedido nao e o ativo desta conversa.");
        request.status=result.status(); request.resultJson=mapper.writeValueAsString(result);
        if (result.toolResults() != null && result.toolResults().stream()
            .anyMatch(tool -> tool.success() && "searchRecentEmails".equals(tool.name())))
            request.emailDataExpiresAt=GoogleEmailRetentionPolicy.expiresAt(Instant.now());
        repository.saveAndFlush(request);
        messages.saveAndFlush(new ConversationMessage(request.conversationId,request.id,request.turnIndex,
            "assistant",result.text(),context.summarizeTools(result.toolResults())));
        conversation.activeRequestId=null;
        conversations.saveAndFlush(conversation);
    }
    private String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 indisponivel."); }
    }
}
