package br.com.gabinetedigital.expense;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.SQLRestriction;
@Entity
@Table(name="expenses")
@SQLRestriction("deleted_at is null")
public class Expense {
    @Id public UUID id;
    @Version public Long version;
    @Column(name="business_id") public UUID businessId;
    @Column(nullable=false, precision=19, scale=2) public BigDecimal amount;
    @Column(nullable=false, length=3) public String currency;
    @Column(name="occurred_on", nullable=false) public LocalDate occurredOn;
    @Column(nullable=false, length=80) public String category;
    @Column(name="category_id") public UUID categoryId;
    @Column(name="category_input_key",length=160) public String categoryInputKey;
    @Column(nullable=false, length=500) public String description;
    @Column(nullable=false, length=120) public String payer;
    @Column(name="created_at") public Instant createdAt;
    @Column(name="deleted_at") public Instant deletedAt;
    @Transient public boolean sheetExportQueued;
    protected Expense() {}
}

