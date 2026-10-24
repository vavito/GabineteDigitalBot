package br.com.gabinetedigital.business;
import jakarta.persistence.*;
import java.util.UUID;
@Entity
@Table(name = "businesses")
public class Business {
    @Id public UUID id;
    @Version public Long version;
    @Column(nullable = false, unique = true, length = 120) public String name;
    @Column(name="normalized_name",nullable=false,length=240) public String normalizedName;
    @Enumerated(EnumType.STRING)
    @Column(name = "financial_context", nullable = false, length = 20)
    public FinancialContext financialContext;
    protected Business() {}
    public Business(UUID id, String name, FinancialContext context) {
        this.id = id; this.name = name; this.normalizedName=BusinessNames.requireName(name); this.financialContext = context;
    }
}

