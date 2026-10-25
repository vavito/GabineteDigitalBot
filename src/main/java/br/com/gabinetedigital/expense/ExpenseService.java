package br.com.gabinetedigital.expense;
import br.com.gabinetedigital.business.BusinessRepository;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class ExpenseService {
    private final ExpenseRepository repository;
    private final BusinessRepository businesses;
    public ExpenseService(ExpenseRepository repository, BusinessRepository businesses) {
        this.repository=repository; this.businesses=businesses;
    }
    @Transactional
    public Expense create(CreateExpense r) {
        var old=repository.findById(r.requestId());
        if(old.isPresent()) {
            var e=old.get();
            if(!Objects.equals(e.businessId,r.businessId()) || e.amount.compareTo(r.amount())!=0
                || !e.currency.equals(r.currency()) || !e.occurredOn.equals(r.occurredOn())
                || !e.category.equals(r.category().strip()) || !e.description.equals(r.description().strip())
                || !e.payer.equals(r.payer().strip())) throw new IllegalStateException("Identificador reutilizado.");
            return e;
        }
        if(r.businessId()!=null && !businesses.existsById(r.businessId()))
            throw new NoSuchElementException("Negocio nao encontrado.");
        var e=new Expense();
        e.id=r.requestId(); e.businessId=r.businessId(); e.amount=r.amount(); e.currency=r.currency();
        e.occurredOn=r.occurredOn(); e.category=r.category().strip();
        e.description=r.description().strip(); e.payer=r.payer().strip();
        return repository.saveAndFlush(e);
    }
}

