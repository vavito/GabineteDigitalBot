package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.approval.ApprovalService.FinanceSheetSyncJob;
import br.com.gabinetedigital.integration.google.GoogleAuthorizationRequiredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthNotConfiguredException;
import br.com.gabinetedigital.integration.google.GoogleScopeRequiredException;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobRecord;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Processes approved spreadsheet exports and sends a durable Telegram result. */
@Service
public class FinanceSpreadsheetSyncWorker {
    public static final String JOB_TYPE = "FINANCE.SHEET_SYNC";
    private static final String WORKER_ID = "finance-spreadsheet-sync-worker";
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);
    private static final ZoneId TIME_ZONE = ZoneId.of("America/Sao_Paulo");

    private final JobQueueService jobs;
    private final ObjectMapper mapper;
    private final ExpenseMetricsService metrics;
    private final GoogleFinanceSpreadsheetGateway spreadsheet;
    private final FinanceSpreadsheetSyncFinalizer finalizer;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public FinanceSpreadsheetSyncWorker(JobQueueService jobs, ObjectMapper mapper,
            ExpenseMetricsService metrics, GoogleFinanceSpreadsheetGateway spreadsheet,
            FinanceSpreadsheetSyncFinalizer finalizer, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jobs = jobs;
        this.mapper = mapper;
        this.metrics = metrics;
        this.spreadsheet = spreadsheet;
        this.finalizer = finalizer;
        this.jdbc = jdbc;
    }

    public boolean processNext() {
        var next = jobs.reserveNext(JOB_TYPE, WORKER_ID, LEASE);
        if (next.isEmpty()) return false;
        JobRecord job = next.get();
        FinanceSheetSyncJob request;
        try {
            request = mapper.readValue(job.payload(), FinanceSheetSyncJob.class);
            if (request.recipient() <= 0 || request.expenseIds().isEmpty() || request.expenseIds().size() > 20)
                throw new IllegalArgumentException("Trabalho de exportação inválido.");
            List<ExpenseMetricsService.ExpenseSheetRow> rows = metrics.expenses(request.expenseIds());
            if (rows.size() != request.expenseIds().size())
                throw new IllegalStateException("Uma ou mais despesas não estão disponíveis.");
            for (var row : rows) {
                String tabName = spreadsheet.syncExpense(row);
                jdbc.update("update expenses set sheet_synced_at = now(), sheet_tab_name = ? where id = ?",
                    tabName, row.id());
            }
            LocalDate today = LocalDate.now(TIME_ZONE);
            LocalDate monthStart = today.withDayOfMonth(1);
            var monthMetrics = metrics.summarizeSynced(monthStart, today);
            spreadsheet.refreshSummary(monthMetrics);
            String message = "Exportação concluída: " + rows.size() + " despesa(s) na planilha financeira.\n"
                + spreadsheet.spreadsheetUrl();
            finalizer.complete(job, request.recipient(), message);
            return true;
        } catch (GoogleAuthorizationRequiredException | GoogleOAuthNotConfiguredException | GoogleScopeRequiredException
                 | IllegalArgumentException | SpreadsheetSyncException permanentFailure) {
            return fail(job, permanentFailure);
        } catch (RuntimeException retryableOrFinal) {
            if (job.attemptCount() >= job.maxAttempts()) return fail(job, retryableOrFinal);
            jobs.fail(job.id(), job.claimToken(), RETRY_DELAY,
                "Falha temporária ao exportar despesas para o Google Sheets (" + retryableOrFinal.getClass().getSimpleName() + ").");
            return false;
        }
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
