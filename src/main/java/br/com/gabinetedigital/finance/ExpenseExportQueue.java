package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.approval.ApprovalService.FinanceSheetSyncJob;
import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobSubmission;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class ExpenseExportQueue {
    private final JobQueueService jobs;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final long recipient;

    public ExpenseExportQueue(JobQueueService jobs, ObjectMapper mapper,
            @Value("${app.google.spreadsheets.enabled:false}") boolean enabled,
            @Value("${app.telegram.allowed-user-id:}") String recipient) {
        this.jobs = jobs;
        this.mapper = mapper;
        this.enabled = enabled;
        this.recipient = recipient.isBlank() ? 0 : Long.parseLong(recipient);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean enqueue(UUID expenseId) {
        if (!enabled) return false;
        var payload = new FinanceSheetSyncJob(null, recipient, List.of(expenseId));
        jobs.enqueue(new JobSubmission(FinanceSpreadsheetSyncWorker.JOB_TYPE,
            mapper.writeValueAsString(payload), Instant.now().plusSeconds(5), 8));
        return true;
    }
}
