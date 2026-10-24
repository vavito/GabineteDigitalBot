package br.com.gabinetedigital.task;
import br.com.gabinetedigital.business.BusinessRepository;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class TaskService {
    private final TaskRepository repository;
    private final BusinessRepository businesses;
    public TaskService(TaskRepository repository, BusinessRepository businesses) {
        this.repository=repository; this.businesses=businesses;
    }
    @Transactional public Task create(CreateTask r) {
        var old=repository.findById(r.requestId());
        if(old.isPresent()) {
            var t=old.get();
            if(!Objects.equals(t.businessId,r.businessId()) || !t.description.equals(r.description().strip())
                || t.priority!=r.priority() || !Objects.equals(t.dueAt,r.dueAt()))
                throw new IllegalStateException("Identificador reutilizado.");
            return t;
        }
        if(r.businessId()!=null && !businesses.existsById(r.businessId()))
            throw new NoSuchElementException("Negocio nao encontrado.");
        var t=new Task(); t.id=r.requestId(); t.businessId=r.businessId();
        t.description=r.description().strip(); t.priority=r.priority(); t.status=TaskStatus.PENDING;
        t.dueAt=r.dueAt(); return repository.saveAndFlush(t);
    }
    @Transactional public Task complete(UUID id) {
        var t=repository.findById(id).orElseThrow(()->new NoSuchElementException("Tarefa nao encontrada."));
        t.status=TaskStatus.COMPLETED;
        return repository.saveAndFlush(t);
    }
}

