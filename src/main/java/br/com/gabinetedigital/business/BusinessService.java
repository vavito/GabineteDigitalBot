package br.com.gabinetedigital.business;

import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BusinessService {
    private final BusinessRepository businesses;
    private final BusinessAliasRepository aliases;
    public BusinessService(BusinessRepository businesses,BusinessAliasRepository aliases) {
        this.businesses=businesses; this.aliases=aliases;
    }
    @Transactional
    public BusinessView create(CreateBusiness request) {
        BusinessNames.requireName(request.name());
        var existing=businesses.findById(request.requestId());
        Business business;
        if(existing.isPresent()) {
            business=existing.get();
            if(!business.name.equals(request.name().strip()) || business.financialContext!=request.financialContext())
                throw new IllegalStateException("Identificador reutilizado.");
        } else business=businesses.saveAndFlush(new Business(request.requestId(),request.name().strip(),request.financialContext()));
        return views(List.of(business)).getFirst();
    }
    @Transactional(readOnly=true)
    public List<BusinessView> list(int page) {
        return views(businesses.findAll(PageRequest.of(page,50,Sort.by("name").and(Sort.by("id")))).getContent());
    }
    @Transactional
    public BusinessView addAlias(UUID businessId,String alias) {
        var normalized=BusinessNames.requireName(alias);
        var business=businesses.findLocked(businessId).orElseThrow(()->new NoSuchElementException("Negocio nao encontrado."));
        if(aliases.findByBusinessIdAndNormalizedAlias(businessId,normalized).isEmpty()) {
            if(aliases.countByBusinessId(businessId)>=20) throw new IllegalArgumentException("Limite de 20 apelidos por negocio atingido.");
            aliases.saveAndFlush(new BusinessAlias(businessId,alias));
        }
        return views(List.of(business)).getFirst();
    }
    @Transactional(readOnly=true)
    public BusinessResolution resolve(String reference,FinancialContext context) {
        var normalized=BusinessNames.requireName(reference);
        List<Business> found;
        var stripped=reference.strip();
        if(stripped.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            found=businesses.findById(UUID.fromString(stripped))
                .filter(b->context==null || b.financialContext==context).stream().toList();
        } else {
            found=businesses.findMatching(normalized,context,PageRequest.of(0,51));
        }
        var status=found.isEmpty()?BusinessResolution.Status.NOT_FOUND:
            found.size()==1?BusinessResolution.Status.RESOLVED:BusinessResolution.Status.AMBIGUOUS;
        return new BusinessResolution(status,views(found.stream().limit(50).toList()),found.size()>50);
    }
    private List<BusinessView> views(List<Business> found) {
        if(found.isEmpty()) return List.of();
        var grouped=new HashMap<UUID,List<String>>();
        for(var alias:aliases.findByBusinessIdInOrderByAliasAsc(found.stream().map(b->b.id).toList()))
            grouped.computeIfAbsent(alias.businessId,key->new ArrayList<>()).add(alias.alias);
        return found.stream().map(b->new BusinessView(b.id,b.name,b.financialContext,
            List.copyOf(grouped.getOrDefault(b.id,List.of())))).toList();
    }
}
