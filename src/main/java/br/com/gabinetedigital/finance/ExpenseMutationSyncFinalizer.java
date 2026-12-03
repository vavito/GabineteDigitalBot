package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.expense.ExpenseMutationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Commits remote-sync completion and its Telegram result together. */
@Service
public class ExpenseMutationSyncFinalizer {
    private final ExpenseMutationService mutations;
    private final DeliveryService deliveries;
    public ExpenseMutationSyncFinalizer(ExpenseMutationService mutations,DeliveryService deliveries){this.mutations=mutations;this.deliveries=deliveries;}

    @Transactional
    public void complete(ExpenseMutationService.SyncTask task,String message){
        mutations.finishSync(task);
        deliveries.create(new DeliverySubmission("telegram:expense-mutation:"+task.actionId()+":synced","TELEGRAM",
            Long.toString(task.userId()),message,3));
    }
    @Transactional
    public void conflict(ExpenseMutationService.SyncTask task,RuntimeException failure,String message){
        mutations.conflictSync(task,failure);
        deliveries.create(new DeliverySubmission("telegram:expense-mutation:"+task.actionId()+":conflict","TELEGRAM",
            Long.toString(task.userId()),message,3));
    }
}
