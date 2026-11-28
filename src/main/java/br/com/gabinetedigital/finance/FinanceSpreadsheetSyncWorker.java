package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.approval.ApprovalService.FinanceSheetSyncJob;
import br.com.gabinetedigital.integration.google.GoogleScopeRequiredException;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobRecord;
import java.time.Duration;
import java.util.List;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Processes approved spreadsheet exports and sends a durable Telegram result. */
@Service
public class FinanceSpreadsheetSyncWorker {
    public static final String JOB_TYPE = "FINANCE.SHEET_SYNC";
    private static final String WORKER_ID = "finance-spreadsheet-sync-worker";
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);

    private final JobQueueService jobs;
    private final ObjectMapper mapper;
    private final ExpenseMetricsService metrics;
    private final GoogleFinanceSpreadsheetGateway spreadsheet;
    private final FinanceSpreadsheetSyncFinalizer finalizer;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public FinanceSpreadsheetSyncWorker(JobQueueService jobs, ObjectMapper mapper,
            ExpenseMetricsService metrics, GoogleFinanceSpreadsheetGateway spreadsheet,
            FinanceSpreadsheetSyncFinalizer finalizer, org.springframework.jdbc.core.JdbcTemplate jdbc,
            org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.jobs = jobs;
        this.mapper = mapper;
        this.metrics = metrics;
        this.spreadsheet = spreadsheet;
        this.finalizer = finalizer;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public boolean processNext() {
        var next = jobs.reserveNext(JOB_TYPE, WORKER_ID, LEASE);
        if (next.isEmpty()) return false;
        JobRecord job = next.get();
        FinanceSheetSyncJob request;
        try {
            request = mapper.readValue(job.payload(), FinanceSheetSyncJob.class);
            if (request.recipient() < 0 || request.expenseIds().isEmpty() || request.expenseIds().size() > 20)
                throw new IllegalArgumentException("Trabalho de exportação inválido.");
            int synced = 0;
            for (var id : request.expenseIds().stream().distinct().toList()) {
                if (Boolean.TRUE.equals(transactions.execute(tx -> syncCurrentExpense(id)))) synced++;
            }
            if (synced > 0) spreadsheet.refreshSummary(metrics::dashboard);
            String message = synced == 0
                ? "Nenhuma despesa ativa ficou disponível para esta exportação."
                : "Sincronização conferida: " + synced + " despesa(s) na planilha financeira.\n"
                    + spreadsheet.spreadsheetUrl();
            finalizer.complete(job, request.recipient(), message);
            return true;
        } catch (IllegalArgumentException permanentFailure) {
            return fail(job, permanentFailure);
        } catch (SpreadsheetSyncException uncertain) {
            if (uncertain.outcome() == SpreadsheetSyncException.Outcome.CONFLICT
                || job.attemptCount() >= job.maxAttempts()) return fail(job, uncertain);
            jobs.fail(job.id(), job.claimToken(), RETRY_DELAY,
                "Gravação ainda não conferida. A próxima tentativa busca o UUID antes de gravar.");
            return false;
        } catch (RuntimeException retryableOrFinal) {
            if (job.attemptCount() >= job.maxAttempts()) return fail(job, retryableOrFinal);
            jobs.fail(job.id(), job.claimToken(), RETRY_DELAY,
                "Falha temporária ao exportar despesas para o Google Sheets (" + retryableOrFinal.getClass().getSimpleName() + ").");
            return false;
        }
    }

    private boolean syncCurrentExpense(java.util.UUID id) {
        // Approved edits and deletions lock this same row. The Sheets operation journal
        // commits independently so a crash after append cannot erase evidence of the attempt.
        var state = jdbc.query("""
            select deleted_at is not null, sheet_synced_at is not null
            from expenses where id = ? for no key update
            """, (rs, row) -> new boolean[]{rs.getBoolean(1), rs.getBoolean(2)}, id);
        if (state.isEmpty() || state.getFirst()[0]) return false;
        if (state.getFirst()[1]) return true;
        String mutation = jdbc.query("""
            select sync_status from expense_mutation_operations
            where expense_id = ? and sync_status not in ('SYNCED','NOT_REQUIRED')
            order by created_at limit 1
            """, (rs, row) -> rs.getString(1), id).stream().findFirst().orElse(null);
        if ("CONFLICT".equals(mutation))
            throw new SpreadsheetSyncException(SpreadsheetSyncException.Outcome.CONFLICT,
                "Uma alteração anterior precisa de conferência.");
        if (mutation != null) throw new IllegalStateException("A alteração aprovada ainda está sincronizando.");
        var row = metrics.expenses(List.of(id)).getFirst();
        String tab = spreadsheet.syncExpense(row);
        jdbc.update("update expenses set sheet_synced_at = now(), sheet_tab_name = ? where id = ?", tab, id);
        return true;
    }

    private boolean fail(JobRecord job, RuntimeException failure) {
        String userMessage = "Não consegui concluir a exportação para a planilha. "
            + "Confira a autorização Google e a disponibilidade do Sheets API; os lançamentos locais continuam salvos. "
            + "Depois da correção, peça a exportação novamente.";
        if (failure instanceof GoogleScopeRequiredException)
            userMessage = "A conta Google precisa ser reconectada para autorizar acesso à planilha. "
                + "Nenhum lançamento local foi perdido; após reconectar, peça a exportação novamente.";
        else if (failure instanceof SpreadsheetSyncException syncFailure
            && syncFailure.outcome() == SpreadsheetSyncException.Outcome.UNKNOWN)
            userMessage = "A exportação pode ter sido aplicada, mas não consegui confirmá-la. "
                + "Pausei novas tentativas para evitar duplicidade. Confira o ID do lançamento na aba antes de pedir outra exportação.";
        else if (failure instanceof SpreadsheetSyncException syncFailure
            && syncFailure.outcome() == SpreadsheetSyncException.Outcome.APPLIED_UNVERIFIED)
            userMessage = "O Google confirmou a gravação, mas não consegui conferir a linha completa. "
                + "Pausei novas tentativas; confira o ID e os nove campos do lançamento antes de pedir outra exportação.";
        else if (failure instanceof SpreadsheetSyncException)
            userMessage = "Encontrei dados divergentes ou duplicados para esse lançamento na planilha. "
                + "Não fiz outra gravação; confira a linha com o mesmo ID antes de tentar novamente.";
        else if (failure instanceof IllegalArgumentException || failure.getMessage() != null
            && failure.getMessage().contains("inconclusiva"))
            userMessage = "A exportação parou para evitar duplicar ou enviar dados incorretos. "
                + "Os lançamentos locais continuam salvos; será necessária conferência antes de tentar novamente.";
        finalizer.fail(job, recipientFrom(job), userMessage,
            "Exportação Google Sheets não concluída (" + failure.getClass().getSimpleName() + ").");
        return false;
    }

    private long recipientFrom(JobRecord job) {
        try {
            return mapper.readValue(job.payload(), FinanceSheetSyncJob.class).recipient();
        } catch (Exception invalidPayload) {
            throw new IllegalStateException("Destinatário da exportação inválido.");
        }
    }
}
