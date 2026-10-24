package br.com.gabinetedigital.expense;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/expenses")
public class ExpenseController {
    private final ExpenseService service;
    private final ExpenseRepository repository;
    public ExpenseController(ExpenseService service, ExpenseRepository repository) {
        this.service=service; this.repository=repository;
    }
    @PostMapping public Expense create(@Valid @RequestBody CreateExpense request) { return service.create(request); }
    @GetMapping public List<Expense> list(@RequestParam UUID businessId,
        @RequestParam(defaultValue="0") @Min(0) int page) {
        return repository.findByBusinessId(businessId,
            PageRequest.of(page,50,Sort.by("occurredOn").descending().and(Sort.by("id")))).getContent();
    }
}

