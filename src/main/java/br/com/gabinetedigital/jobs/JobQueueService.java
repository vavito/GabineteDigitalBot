package br.com.gabinetedigital.jobs;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Persistent queue primitives. Job handlers and polling are supplied by later sprint work. */
@Service
public class JobQueueService {
    private static final int MAX_ATTEMPTS_LIMIT = 20;
    private static final int MAX_PAYLOAD_LENGTH = 1_000_000;
    private static final int MAX_ERROR_LENGTH = 2_000;
    private static final Duration MAX_LEASE = Duration.ofDays(7);
    private static final Duration MAX_RETRY_DELAY = Duration.ofDays(365);
    private static final RowMapper<JobRecord> JOB_MAPPER = JobQueueService::mapJob;

    private final JdbcTemplate jdbc;
    private final Clock clock = Clock.systemUTC();

    public JobQueueService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public JobRecord enqueue(JobSubmission submission) {
        validateSubmission(submission);
        Instant now = clock.instant();
        UUID id = UUID.randomUUID();
        Instant availableAt = submission.availableAt() == null ? now.minusMillis(1) : submission.availableAt();
        jdbc.update("""
            insert into background_jobs
                (id, job_type, payload, status, available_at, attempt_count, max_attempts, created_at, updated_at)
            values (?, ?, ?, 'QUEUED', ?, 0, ?, ?, ?)
            """, id, submission.type().strip(), submission.payload(), timestamp(availableAt),
            submission.maxAttempts(), timestamp(now), timestamp(now));
        return getRequired(id);
    }

    /** Atomically reserves one ready job, skipping rows currently locked by other workers. */
    @Transactional
    public Optional<JobRecord> reserveNext(String workerId, Duration lease) {
        return reserveNext(null, workerId, lease);
    }

    /** Atomically reserves one ready job of a specific type, leaving other work for its own handler. */
    @Transactional
    public Optional<JobRecord> reserveNext(String jobType, String workerId, Duration lease) {
        if (jobType != null && !jobType.strip().matches("[A-Za-z][A-Za-z0-9_.-]{0,79}"))
            throw new IllegalArgumentException("Tipo de trabalho invalido.");
        requireWorker(workerId);
        requirePositive(lease, "lease");
        if (lease.compareTo(MAX_LEASE) > 0) throw new IllegalArgumentException("A reserva nao pode exceder 7 dias.");
        Instant now = clock.instant();
        failExhaustedExpired(now, jobType);

        String filter = jobType == null ? "" : "job_type = ? and ";
        String candidateSql = """
            select id from background_jobs
            where %s((status = 'QUEUED' and available_at <= ? and attempt_count < max_attempts)
               or (status = 'PROCESSING' and locked_until <= ? and attempt_count < max_attempts))
            order by available_at, created_at, id
            limit 1
            for update skip locked
            """.formatted(filter);
        List<UUID> candidates = jobType == null
            ? jdbc.query(candidateSql, (rs, rowNum) -> rs.getObject("id", UUID.class), timestamp(now), timestamp(now))
            : jdbc.query(candidateSql, (rs, rowNum) -> rs.getObject("id", UUID.class),
                jobType.strip(), timestamp(now), timestamp(now));
        if (candidates.isEmpty()) return Optional.empty();

        UUID id = candidates.getFirst();
        UUID claimToken = UUID.randomUUID();
        String updateSql = """
            update background_jobs
            set status = 'PROCESSING', attempt_count = attempt_count + 1,
                locked_until = ?, claimed_by = ?, claim_token = ?, updated_at = ?,
                last_error = case when status = 'PROCESSING'
                    then 'Reserva anterior expirou antes de concluir o trabalho.' else last_error end
            where id = ? and %s((status = 'QUEUED' and available_at <= ? and attempt_count < max_attempts)
                or (status = 'PROCESSING' and locked_until <= ? and attempt_count < max_attempts))
            """.formatted(filter);
        int changed = jobType == null
            ? jdbc.update(updateSql, timestamp(now.plus(lease)), workerId.strip(), claimToken, timestamp(now), id,
                timestamp(now), timestamp(now))
            : jdbc.update(updateSql, timestamp(now.plus(lease)), workerId.strip(), claimToken, timestamp(now), id,
                jobType.strip(), timestamp(now), timestamp(now));
        if (changed != 1) throw new IllegalStateException("Falha ao reservar trabalho bloqueado.");
        return Optional.of(getRequired(id));
    }

    @Transactional
    public JobRecord complete(UUID id, UUID claimToken) {
        JobRecord job = lockClaim(id, claimToken);
        Instant now = clock.instant();
        jdbc.update("""
            update background_jobs
            set status = 'COMPLETED', locked_until = null, claimed_by = null, claim_token = null,
                last_error = null, updated_at = ?
            where id = ?
            """, timestamp(now), job.id());
        return getRequired(job.id());
    }

    /** Releases a failed claim, retrying after retryDelay until maxAttempts is reached. */
    @Transactional
    public JobRecord fail(UUID id, UUID claimToken, Duration retryDelay, String error) {
        requireNonNegative(retryDelay, "retryDelay");
        if (retryDelay.compareTo(MAX_RETRY_DELAY) > 0)
            throw new IllegalArgumentException("O reagendamento nao pode exceder 365 dias.");
        JobRecord job = lockClaim(id, claimToken);
        Instant now = clock.instant();
        JobStatus nextStatus = job.attemptCount() >= job.maxAttempts() ? JobStatus.FAILED : JobStatus.QUEUED;
        Instant nextAvailableAt = nextStatus == JobStatus.QUEUED ? now.plus(retryDelay) : job.availableAt();
        jdbc.update("""
            update background_jobs
            set status = ?, available_at = ?, locked_until = null, claimed_by = null, claim_token = null,
                last_error = ?, updated_at = ?
            where id = ?
            """, nextStatus.name(), timestamp(nextAvailableAt), truncate(error), timestamp(now), job.id());
        return getRequired(job.id());
    }

    @Transactional
    public JobRecord failPermanently(UUID id, UUID claimToken, String error) {
        JobRecord job = lockClaim(id, claimToken);
        Instant now = clock.instant();
        jdbc.update("""
            update background_jobs
            set status = 'FAILED', locked_until = null, claimed_by = null, claim_token = null,
                last_error = ?, updated_at = ?
            where id = ?
            """, truncate(error), timestamp(now), job.id());
        return getRequired(job.id());
    }

    @Transactional(readOnly = true)
    public Optional<JobRecord> find(UUID id) {
        return jdbc.query("select * from background_jobs where id = ?", JOB_MAPPER, id).stream().findFirst();
    }

    private void failExhaustedExpired(Instant now, String jobType) {
        String filter = jobType == null ? "" : "job_type = ? and ";
        String sql = """
            update background_jobs
            set status = 'FAILED', locked_until = null, claimed_by = null, claim_token = null,
                last_error = case when last_error is null then 'Tentativas esgotadas apos expiracao da reserva.' else last_error end,
                updated_at = ?
            where %sstatus = 'PROCESSING' and locked_until <= ? and attempt_count >= max_attempts
            """.formatted(filter);
        if (jobType == null) jdbc.update(sql, timestamp(now), timestamp(now));
        else jdbc.update(sql, timestamp(now), jobType.strip(), timestamp(now));
    }

    private JobRecord lockClaim(UUID id, UUID claimToken) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(claimToken, "claimToken");
        List<JobRecord> jobs = jdbc.query("""
            select * from background_jobs where id = ? and status = 'PROCESSING' and claim_token = ? for update
            """, JOB_MAPPER, id, claimToken);
        if (jobs.isEmpty()) throw new IllegalStateException("Reserva inexistente, expirada ou ja encerrada.");
        return jobs.getFirst();
    }

    private JobRecord getRequired(UUID id) {
        return find(id).orElseThrow(() -> new NoSuchElementException("Trabalho nao encontrado."));
    }

    private static JobRecord mapJob(ResultSet rs, int rowNum) throws SQLException {
        return new JobRecord(rs.getObject("id", UUID.class), rs.getString("job_type"), rs.getString("payload"),
            JobStatus.valueOf(rs.getString("status")), instant(rs, "available_at"), rs.getInt("attempt_count"),
            rs.getInt("max_attempts"), nullableInstant(rs, "locked_until"), rs.getString("claimed_by"),
            rs.getObject("claim_token", UUID.class), rs.getString("last_error"), instant(rs, "created_at"),
            instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column).toInstant();
    }

    private static Instant nullableInstant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Timestamp timestamp(Instant value) {
        return Timestamp.from(value);
    }

    private static void validateSubmission(JobSubmission submission) {
        Objects.requireNonNull(submission, "submission");
        if (submission.type() == null || !submission.type().strip().matches("[A-Za-z][A-Za-z0-9_.-]{0,79}"))
            throw new IllegalArgumentException("Tipo de trabalho invalido.");
        if (submission.payload() == null || submission.payload().getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_LENGTH)
            throw new IllegalArgumentException("Conteudo ausente ou acima de 1 MB.");
        if (submission.maxAttempts() < 1 || submission.maxAttempts() > MAX_ATTEMPTS_LIMIT)
            throw new IllegalArgumentException("Tentativas devem ficar entre 1 e 20.");
    }

    private static void requireWorker(String workerId) {
        if (workerId == null || workerId.isBlank() || workerId.strip().length() > 120)
            throw new IllegalArgumentException("Identificador do executor deve ter de 1 a 120 caracteres.");
    }

    private static void requirePositive(Duration duration, String name) {
        if (duration == null || duration.isZero() || duration.isNegative())
            throw new IllegalArgumentException(name + " deve ser maior que zero.");
    }

    private static void requireNonNegative(Duration duration, String name) {
        if (duration == null || duration.isNegative())
            throw new IllegalArgumentException(name + " nao pode ser negativo.");
    }

    private static String truncate(String error) {
        if (error == null || error.isBlank()) return "Falha sem detalhes.";
        String clean = error.strip();
        return clean.length() <= MAX_ERROR_LENGTH ? clean : clean.substring(0, MAX_ERROR_LENGTH);
    }
}
