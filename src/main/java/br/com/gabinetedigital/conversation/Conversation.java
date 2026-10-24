package br.com.gabinetedigital.conversation;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="conversations")
public class Conversation {
    @Id public UUID id;
    @Version public Long version;
    @Column(name="created_at",nullable=false) public Instant createdAt;
    @Column(name="next_turn",nullable=false) public long nextTurn;
    @Column(name="active_request_id") public UUID activeRequestId;
    protected Conversation() {}
    public Conversation(UUID id) { this.id=id; this.createdAt=Instant.now(); }
}
