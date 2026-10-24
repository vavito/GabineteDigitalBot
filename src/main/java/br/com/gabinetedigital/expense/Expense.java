package br.com.gabinetedigital.expense;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
@Entity
@Table(name="expenses")
public class Expense {
    @Id public UUID id;
    @Version public Long version;
    @Column(name="business_id", nullable=false) public UUID businessId;
    @Column(nullable=false, precision=19, scale=2) public BigDecimal amount;
    @Column(nullable=false, length=3) public String currency;
    @Column(name="occurred_on", nullable=false) public LocalDate occurredOn;
    @Column(nullable=false, length=80) public String category;
    @Column(nullable=false, length=500) public String description;
    @Column(nullable=false, length=120) public String payer;
    protected Expense() {}
}

