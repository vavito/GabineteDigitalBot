package br.com.gabinetedigital.ai;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="assistant_requests")
public class AssistantRequest {
    @Id public UUID id;
    @Version public Long version;
    @Column(name="message_hash",nullable=false,length=64) public String messageHash;
    @Column(name="conversation_id",nullable=false) public UUID conversationId;
    @Column(name="turn_index",nullable=false) public long turnIndex;
    @Column(nullable=false,length=20) public String status;
    @Column(name="created_at",nullable=false) public Instant createdAt;
    @Column(name="result_json",columnDefinition="text") public String resultJson;
    @Column(name="email_data_expires_at") public Instant emailDataExpiresAt;
    protected AssistantRequest() {}
}
