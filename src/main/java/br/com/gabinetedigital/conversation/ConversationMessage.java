package br.com.gabinetedigital.conversation;

import jakarta.persistence.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="conversation_messages")
public class ConversationMessage {
    @Id public UUID id;
    @Column(name="conversation_id",nullable=false) public UUID conversationId;
    @Column(name="request_id",nullable=false) public UUID requestId;
    @Column(name="turn_index",nullable=false) public long turnIndex;
    @Column(nullable=false,length=10) public String role;
    @Column(nullable=false,columnDefinition="text") public String content;
    @Column(name="tool_context",columnDefinition="text") public String toolContext;
    @Column(name="created_at",nullable=false) public Instant createdAt;
    protected ConversationMessage() {}
    public ConversationMessage(UUID conversationId,UUID requestId,long turnIndex,String role,String content,String toolContext) {
        this.id=UUID.nameUUIDFromBytes((requestId+":"+role).getBytes(StandardCharsets.UTF_8));
        this.conversationId=conversationId; this.requestId=requestId; this.turnIndex=turnIndex;
        this.role=role; this.content=content; this.toolContext=toolContext; this.createdAt=Instant.now();
    }
}
