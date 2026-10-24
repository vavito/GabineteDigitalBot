package br.com.gabinetedigital.task;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
@Entity
@Table(name="tasks")
public class Task {
    @Id public UUID id;
    @Version public Long version;
    @Column(name="business_id") public UUID businessId;
    @Column(nullable=false, length=500) public String description;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=10) public Priority priority;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=10) public TaskStatus status;
    @Column(name="due_at") public Instant dueAt;
    protected Task() {}
}

