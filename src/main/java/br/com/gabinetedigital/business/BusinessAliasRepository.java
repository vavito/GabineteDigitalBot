package br.com.gabinetedigital.business;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BusinessAliasRepository extends JpaRepository<BusinessAlias,UUID> {
    Optional<BusinessAlias> findByBusinessIdAndNormalizedAlias(UUID businessId,String normalizedAlias);
    List<BusinessAlias> findByBusinessIdInOrderByAliasAsc(List<UUID> businessIds);
    long countByBusinessId(UUID businessId);
}
