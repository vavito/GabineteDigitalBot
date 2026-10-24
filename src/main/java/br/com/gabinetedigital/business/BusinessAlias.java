package br.com.gabinetedigital.business;

import jakarta.persistence.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Entity
@Table(name="business_aliases")
public class BusinessAlias {
    @Id public UUID id;
    @Version public Long version;
    @Column(name="business_id",nullable=false) public UUID businessId;
    @Column(nullable=false,length=120) public String alias;
    @Column(name="normalized_alias",nullable=false,length=240) public String normalizedAlias;
    protected BusinessAlias() {}
    public BusinessAlias(UUID businessId,String alias) {
        this.businessId=businessId; this.alias=alias.strip();
        this.normalizedAlias=BusinessNames.requireName(alias);
        this.id=UUID.nameUUIDFromBytes((businessId+":"+normalizedAlias).getBytes(StandardCharsets.UTF_8));
    }
}
