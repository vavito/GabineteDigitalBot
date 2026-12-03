package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.expense.ExpenseMutationService;
import org.springframework.stereotype.Service;

/** Reconciles approved domain mutations with the app-managed sheet using a durable database outbox. */
@Service
public class ExpenseMutationSyncWorker {
    private final ExpenseMutationService mutations;
    private final GoogleFinanceSpreadsheetGateway spreadsheet;
    private final ExpenseMetricsService metrics;
    private final ExpenseMutationSyncFinalizer finalizer;

    public ExpenseMutationSyncWorker(ExpenseMutationService mutations,GoogleFinanceSpreadsheetGateway spreadsheet,
                                     ExpenseMetricsService metrics,ExpenseMutationSyncFinalizer finalizer){
        this.mutations=mutations;this.spreadsheet=spreadsheet;this.metrics=metrics;this.finalizer=finalizer;
    }

    public boolean processNext(){
        var reserved=mutations.reserveSync();if(reserved.isEmpty())return false;
        ExpenseMutationService.SyncTask task=reserved.get();
        try{
            var mutation=mutations.syncPayload(task);
            String tab=spreadsheet.syncMutation(mutation);
            mutations.recordSheetSynced(task,tab);
            spreadsheet.refreshSummary(metrics::dashboard);
            String message="A alteração da despesa foi confirmada na planilha financeira: "+spreadsheet.spreadsheetUrl();
            finalizer.complete(task,message);
            return true;
        }catch(SpreadsheetSyncException conflict){
            if(conflict.outcome()==SpreadsheetSyncException.Outcome.CONFLICT){
                finalizer.conflict(task,conflict,"A despesa foi alterada no app, mas a planilha tem dados divergentes. Pausei a sincronização para conferência; o registro local e a auditoria foram preservados.");
                return false;
            }
            mutations.retrySync(task,conflict);return false;
        }catch(RuntimeException retryable){
            mutations.retrySync(task,retryable);return false;
        }
    }
}
