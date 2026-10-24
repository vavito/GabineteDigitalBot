package br.com.gabinetedigital.ai;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface LlmBudgetRepository extends JpaRepository<LlmBudgetState,Integer> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from LlmBudgetState b where b.id=1")
    Optional<LlmBudgetState> findLocked();
}
