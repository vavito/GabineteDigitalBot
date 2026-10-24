package br.com.gabinetedigital.business;
import java.util.*;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
public interface BusinessRepository extends JpaRepository<Business, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Business b where b.id=:id")
    Optional<Business> findLocked(@Param("id") UUID id);
    @Query("""
        select b from Business b where (:context is null or b.financialContext=:context)
        and (b.normalizedName=:reference or b.id in
            (select a.businessId from BusinessAlias a where a.normalizedAlias=:reference))
        order by b.name,b.id
        """)
    List<Business> findMatching(@Param("reference") String reference,@Param("context") FinancialContext context,Pageable pageable);
}

