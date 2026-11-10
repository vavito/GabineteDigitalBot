package br.com.gabinetedigital.summary;

import br.com.gabinetedigital.jobs.JobQueueService;
import br.com.gabinetedigital.jobs.JobSubmission;
import br.com.gabinetedigital.jobs.JobStatus;
import br.com.gabinetedigital.integration.google.GoogleEmailRetentionPolicy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Persistently schedules at most one daily summary per Sao Paulo calendar date. */
@Service
public class SummaryRunService {
    public static final String JOB_TYPE = "SUMMARY.DAILY";
    public static final ZoneId TIME_ZONE = ZoneId.of("America/Sao_Paulo");
    public static final LocalTime SEND_TIME = LocalTime.of(6, 0);
    private static final int MAX_SNAPSHOT_LENGTH = 1_000_000;
    private static final int MAX_ERROR_LENGTH = 2_000;
    private static final RowMapper<SummaryRunRecord> MAPPER = SummaryRunService::mapRun;

    private final JdbcTemplate jdbc;
    private final JobQueueService jobs;

    public SummaryRunService(JdbcTemplate jdbc, JobQueueService jobs) {
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    /** Scheduler entrypoint; an Instant always maps to a date in the product's fixed local zone. */
    @Transactional
    public SummaryRunRecord scheduleCurrentDate(Instant now) {
        Objects.requireNonNull(now, "now");
        return scheduleDate(now.atZone(TIME_ZONE).toLocalDate());
    }

    /** Creates the queue item at 06:00 local time and returns the existing run on repeat calls. */
    @Transactional
    public SummaryRunRecord scheduleDate(LocalDate date) {
        Objects.requireNonNull(date, "date");
        List<Integer> guard = jdbc.query("""
            select id from summary_run_idempotency_guard where id = 1 for update
            """, (rs, rowNum) -> rs.getInt("id"));
        if (guard.isEmpty()) throw new IllegalStateException("Protecao de agendamento diario nao inicializada.");

        Optional<SummaryRunRecord> existing = find(date);
        if (existing.isPresent()) {
            // Bring forward untouched jobs queued by the previous 07:00 schedule.
            jdbc.update("""
                update background_jobs set available_at = ?
                where id = ? and status = 'QUEUED' and attempt_count = 0 and available_at = ?
                """, Timestamp.from(date.atTime(SEND_TIME).atZone(TIME_ZONE).toInstant()),
                existing.get().jobId(), Timestamp.from(date.atTime(7, 0).atZone(TIME_ZONE).toInstant()));
            return existing.get();
        }

        Instant now = Instant.now();
        Instant scheduledAt = date.atTime(SEND_TIME).atZone(TIME_ZONE).toInstant();
        var job = jobs.enqueue(new JobSubmission(JOB_TYPE, date.toString(), scheduledAt, 3));
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into summary_runs
                (id, summary_date, time_zone, job_id, status, created_at, updated_at)
            values (?, ?, ?, ?, 'QUEUED', ?, ?)
            """, id, java.sql.Date.valueOf(date), TIME_ZONE.getId(), job.id(), Timestamp.from(now), Timestamp.from(now));
        return getRequired(date);
    }

    @Transactional(readOnly = true)
    public Optional<SummaryRunRecord> find(LocalDate date) {
        Objects.requireNonNull(date, "date");
        return jdbc.query("select * from summary_runs where summary_date = ?", MAPPER,
            java.sql.Date.valueOf(date)).stream().findFirst();
    }

    @Transactional
    public SummaryRunRecord markProcessing(UUID jobId) {
        Objects.requireNonNull(jobId, "jobId");
        int changed = jdbc.update("""
            update summary_runs set status = 'PROCESSING', updated_at = ?
            where job_id = ? and status in ('QUEUED', 'PROCESSING')
            """, Timestamp.from(Instant.now()), jobId);
        if (changed != 1) throw new IllegalStateException("Execucao diaria inexistente ou ja encerrada.");
        return getRequiredByJob(jobId);
    }

    @Transactional
    public SummaryRunRecord complete(UUID jobId, UUID claimToken, String snapshotJson) {
        Objects.requireNonNull(snapshotJson, "snapshotJson");
        if (snapshotJson.length() > MAX_SNAPSHOT_LENGTH)
            throw new IllegalArgumentException("Resumo serializado excede 1 MB.");
        jobs.complete(jobId, claimToken);
        Instant now = Instant.now();
        Timestamp emailDataExpiresAt = Timestamp.from(GoogleEmailRetentionPolicy.expiresAt(now));
        int changed = jdbc.update("""
            update summary_runs
            set status = 'COMPLETED', snapshot_json = ?, email_data_expires_at = ?,
                last_error = null, completed_at = ?, updated_at = ?
            where job_id = ? and status = 'PROCESSING'
            """, snapshotJson, emailDataExpiresAt, Timestamp.from(now), Timestamp.from(now), jobId);
        if (changed != 1) throw new IllegalStateException("Execucao diaria nao estava em processamento.");
        return getRequiredByJob(jobId);
    }

    @Transactional
    public SummaryRunRecord fail(UUID jobId, UUID claimToken, Duration retryDelay, String error) {
        var job = jobs.fail(jobId, claimToken, retryDelay, error);
        String nextStatus = job.status() == JobStatus.QUEUED ? "QUEUED" : "FAILED";
        Instant now = Instant.now();
        int changed = jdbc.update("""
            update summary_runs set status = ?, last_error = ?, updated_at = ?
            where job_id = ? and status in ('PROCESSING', 'QUEUED')
            """, nextStatus, truncate(error), Timestamp.from(now), jobId);
        if (changed != 1) throw new IllegalStateException("Execucao diaria inexistente ou ja encerrada.");
        return getRequiredByJob(jobId);
    }

    private SummaryRunRecord getRequired(LocalDate date) {
        return find(date).orElseThrow(() -> new NoSuchElementException("Execucao diaria nao encontrada."));
    }

    private SummaryRunRecord getRequiredByJob(UUID jobId) {
        return jdbc.query("select * from summary_runs where job_id = ?", MAPPER, jobId).stream().findFirst()
            .orElseThrow(() -> new NoSuchElementException("Execucao diaria nao encontrada."));
    }

    private static SummaryRunRecord mapRun(ResultSet rs, int rowNum) throws SQLException {
        Timestamp completed = rs.getTimestamp("completed_at");
        return new SummaryRunRecord(rs.getObject("id", UUID.class), rs.getDate("summary_date").toLocalDate(),
            rs.getString("time_zone"), rs.getObject("job_id", UUID.class),
            SummaryRunStatus.valueOf(rs.getString("status")), rs.getString("snapshot_json"),
            rs.getString("last_error"), rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant(), completed == null ? null : completed.toInstant());
    }

    private static String truncate(String error) {
        if (error == null || error.isBlank()) return "Falha ao compor o resumo diario.";
        String clean = error.strip();
        return clean.length() <= MAX_ERROR_LENGTH ? clean : clean.substring(0, MAX_ERROR_LENGTH);
    }
}
