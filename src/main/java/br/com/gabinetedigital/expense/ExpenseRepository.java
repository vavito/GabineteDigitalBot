package br.com.gabinetedigital.expense;
import java.util.UUID;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;
public interface ExpenseRepository extends JpaRepository<Expense, UUID> {
    Page<Expense> findByBusinessId(UUID businessId, Pageable pageable);
}

