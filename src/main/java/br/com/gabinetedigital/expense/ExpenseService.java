package br.com.gabinetedigital.expense;
import br.com.gabinetedigital.business.BusinessRepository;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class ExpenseService {
    private final ExpenseRepository repository;
    private final BusinessRepository businesses;
    private final ExpenseCategoryService categories;
    public ExpenseService(ExpenseRepository repository, BusinessRepository businesses, ExpenseCategoryService categories) {
        this.repository=repository; this.businesses=businesses; this.categories=categories;
    }
    @org.springframework.beans.factory.annotation.Autowired
    private br.com.gabinetedigital.finance.ExpenseExportQueue exports;
    @Transactional
    public Expense create(CreateExpense r) {
        var old=repository.findById(r.requestId());
        if(old.isPresent()) {
            var e=old.get();
            if(!Objects.equals(e.businessId,r.businessId()) || e.amount.compareTo(r.amount())!=0
                || !e.currency.equals(r.currency()) || !e.occurredOn.equals(r.occurredOn())
                || !(Objects.equals(e.categoryInputKey,ExpenseCategoryService.normalize(r.category()))
                    || e.category.equals(r.category().strip()) || e.categoryId!=null && e.categoryId.toString().equals(r.category().strip()))
                || !e.description.equals(r.description().strip())
                || !e.payer.equals(r.payer().strip())) throw new IllegalStateException("Identificador reutilizado.");
            return e;
        }
        if(r.businessId()!=null && !businesses.existsById(r.businessId()))
            throw new NoSuchElementException("Negocio nao encontrado.");
        var category=categories.resolve(r.category());
        var e=new Expense();
        e.id=r.requestId(); e.businessId=r.businessId(); e.amount=r.amount(); e.currency=r.currency();
        e.occurredOn=r.occurredOn(); e.category=category.name(); e.categoryId=category.id();
        e.categoryInputKey=ExpenseCategoryService.normalize(r.category());
        e.description=r.description().strip(); e.payer=r.payer().strip(); e.createdAt=Instant.now();
        Expense saved = repository.saveAndFlush(e);
        if (exports != null) saved.sheetExportQueued = exports.enqueue(saved.id);
        return saved;
    }
}

