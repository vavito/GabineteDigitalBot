package br.com.gabinetedigital.summary;

import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobRecord;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Processes only the daily-summary job type; external source reads occur outside DB transactions. */
@Service
public class DailySummaryWorker {
    private static final String WORKER_ID = "daily-summary-worker";
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration RETRY_DELAY = Duration.ofMinutes(1);

    private final JobQueueService jobs;
    private final SummaryRunService runs;
    private final SummarySourcesService sources;
    private final ObjectMapper objectMapper;

    public DailySummaryWorker(JobQueueService jobs, SummaryRunService runs,
                              SummarySourcesService sources, ObjectMapper objectMapper) {
        this.jobs = jobs;
        this.runs = runs;
        this.sources = sources;
        this.objectMapper = objectMapper;
    }

    public Optional<SummaryRunRecord> processNext() {
        Optional<JobRecord> next = jobs.reserveNext(SummaryRunService.JOB_TYPE, WORKER_ID, LEASE);
        if (next.isEmpty()) return Optional.empty();
        JobRecord job = next.get();
        LocalDate date;
        try {
            date = LocalDate.parse(job.payload());
        } catch (RuntimeException invalidPayload) {
            jobs.fail(job.id(), job.claimToken(), RETRY_DELAY, "Payload invalido para resumo diario.");
            return Optional.empty();
        }

        try {
            runs.markProcessing(job.id());
            SummarySnapshot snapshot = sources.collectDaily(new SummaryRequest(date, SummaryRunService.TIME_ZONE));
            String serialized = objectMapper.writeValueAsString(snapshot);
            return Optional.of(runs.complete(job.id(), job.claimToken(), serialized));
        } catch (Exception failure) {
            return Optional.of(runs.fail(job.id(), job.claimToken(), RETRY_DELAY,
                "Falha ao consultar fontes ou persistir o resumo diario."));
        }
    }
}
