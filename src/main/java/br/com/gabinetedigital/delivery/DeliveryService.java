package br.com.gabinetedigital.delivery;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Persistent delivery state machine. Sending itself happens outside database transactions. */
@Service
public class DeliveryService {
    private static final int MAX_ATTEMPTS = 20;
    private static final int MAX_CONTENT_BYTES = 100_000;
    private static final int MAX_ERROR_LENGTH = 2_000;
    private static final int MAX_PROVIDER_ID_LENGTH = 200;
    private static final Duration MAX_LEASE = Duration.ofDays(7);
    private static final Duration MAX_RETRY_DELAY = Duration.ofDays(365);
    private static final RowMapper<DeliveryRecord> MAPPER = DeliveryService::mapDelivery;

    private final JdbcTemplate jdbc;
    private final Clock clock = Clock.systemUTC();

    public DeliveryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Marks a response containing Gmail-derived text for later database redaction. */
    @Transactional
    public void markEmailDataForExpiry(UUID id, Instant expiresAt) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(expiresAt, "expiresAt");
        jdbc.update("""
            UPDATE deliveries
            SET email_data_expires_at = COALESCE(email_data_expires_at, ?)
            WHERE id = ?
            """, timestamp(expiresAt), id);
    }

    /** Repeated keys return the original row; reusing a key for different content is rejected. */
    @Transactional
    public DeliveryRecord create(DeliverySubmission submission) {
        validate(submission);
        List<Integer> guard = jdbc.query("""
            select id from delivery_idempotency_guard where id = 1 for update
            """, (rs, rowNum) -> rs.getInt("id"));
        if (guard.isEmpty()) throw new IllegalStateException("Protecao de idempotencia nao inicializada.");

        Optional<DeliveryRecord> existing = findByKey(submission.idempotencyKey().strip());
        if (existing.isPresent()) {
            DeliveryRecord saved = existing.get();
            if (!matches(saved, submission))
                throw new IllegalStateException("Chave idempotente ja usada para outra entrega.");
            return saved;
        }

        Instant now = clock.instant();
        Instant availableAt = submission.availableAt() == null ? now.minusMillis(1) : submission.availableAt();
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into deliveries
                (id, idempotency_key, channel, recipient, content, reply_markup_json, status, available_at,
                 attempt_count, max_attempts, created_at, updated_at, expires_at)
            values (?, ?, ?, ?, ?, ?, 'PENDING', ?, 0, ?, ?, ?, ?)
            """, id, submission.idempotencyKey().strip(), submission.channel().strip().toUpperCase(Locale.ROOT),
            submission.recipient().strip(), submission.content(), submission.replyMarkupJson(), timestamp(availableAt),
            submission.maxAttempts(), timestamp(now), timestamp(now),
            submission.expiresAt() == null ? null : timestamp(normalizedExpiry(submission.expiresAt())));
        return getRequired(id);
    }

    /** Claims one due delivery. Expired sends become UNKNOWN instead of being retried blindly. */
    @Transactional
    public Optional<DeliveryRecord> claimNext(Duration lease) {
        return claimNext(null, lease);
    }

    /** Claims only one channel, so a channel-specific sender cannot consume unrelated deliveries. */
    @Transactional
    public Optional<DeliveryRecord> claimNext(String channel, Duration lease) {
        requirePositive(lease, "lease");
        if (lease.compareTo(MAX_LEASE) > 0) throw new IllegalArgumentException("A reserva nao pode exceder 7 dias.");
        String normalizedChannel = normalizeChannel(channel);
        Instant now = clock.instant();
        String channelFilter = normalizedChannel == null ? "" : " and channel = ?";
        Object[] expiryArgs = normalizedChannel == null
            ? new Object[] {timestamp(now), timestamp(now)}
            : new Object[] {timestamp(now), timestamp(now), normalizedChannel};
        jdbc.update("""
            update deliveries set status = 'FAILED',
                last_error = 'Janela de entrega expirada; notificacao nao enviada.', updated_at = ?
            where status = 'PENDING' and expires_at <= ?%s
            """.formatted(channelFilter), expiryArgs);
        Object[] staleArgs = normalizedChannel == null
            ? new Object[] {timestamp(now), timestamp(now)}
            : new Object[] {timestamp(now), timestamp(now), normalizedChannel};
        jdbc.update("""
            update deliveries
            set status = 'UNKNOWN', locked_until = null, claim_token = null,
                last_error = 'A reserva expirou durante o envio; o resultado e incerto e nao sera reenviado automaticamente.',
                updated_at = ?
            where status = 'SENDING' and locked_until <= ?%s
            """.formatted(channelFilter), staleArgs);

        List<UUID> candidates = jdbc.query("""
            select id from deliveries
            where status = 'PENDING' and available_at <= ? and attempt_count < max_attempts
                and (expires_at is null or expires_at > ?)%s
            order by available_at, created_at, id
            limit 1
            for update skip locked
            """.formatted(channelFilter), (rs, rowNum) -> rs.getObject("id", UUID.class),
            normalizedChannel == null ? new Object[] {timestamp(now), timestamp(now)}
                : new Object[] {timestamp(now), timestamp(now), normalizedChannel});
        if (candidates.isEmpty()) return Optional.empty();

        UUID id = candidates.getFirst();
        UUID claimToken = UUID.randomUUID();
        int changed = jdbc.update("""
            update deliveries
            set status = 'SENDING', attempt_count = attempt_count + 1, locked_until = ?,
                claim_token = ?, updated_at = ?
            where id = ? and status = 'PENDING' and attempt_count < max_attempts
            """, timestamp(now.plus(lease)), claimToken, timestamp(now), id);
        if (changed != 1) throw new IllegalStateException("Falha ao reservar entrega bloqueada.");
        return Optional.of(getRequired(id));
    }

    @Transactional
    public DeliveryRecord markSent(UUID id, UUID claimToken, String providerMessageId) {
        DeliveryRecord delivery = lockClaim(id, claimToken);
        validateProviderMessageId(providerMessageId);
        jdbc.update("""
            update deliveries
            set status = 'SENT', locked_until = null, claim_token = null,
                provider_message_id = ?, last_error = null, updated_at = ?
            where id = ?
            """, normalizeOptional(providerMessageId), timestamp(clock.instant()), delivery.id());
        return getRequired(delivery.id());
    }

    @Transactional
    public DeliveryRecord recordFailure(UUID id, UUID claimToken, DeliveryFailure.Certainty certainty,
                                        Duration retryDelay, String error) {
        Objects.requireNonNull(certainty, "certainty");
        requireNonNegative(retryDelay, "retryDelay");
        if (retryDelay.compareTo(MAX_RETRY_DELAY) > 0)
            throw new IllegalArgumentException("O reagendamento nao pode exceder 365 dias.");
        DeliveryRecord delivery = lockClaim(id, claimToken);
        DeliveryStatus nextStatus = switch (certainty) {
            case UNCERTAIN -> DeliveryStatus.UNKNOWN;
            case PERMANENT -> DeliveryStatus.FAILED;
            case RETRYABLE -> delivery.attemptCount() >= delivery.maxAttempts()
                ? DeliveryStatus.FAILED : DeliveryStatus.PENDING;
        };
        Instant now = clock.instant();
        Instant availableAt = nextStatus == DeliveryStatus.PENDING ? now.plus(retryDelay) : delivery.availableAt();
        jdbc.update("""
            update deliveries
            set status = ?, available_at = ?, locked_until = null, claim_token = null,
                last_error = ?, updated_at = ?
            where id = ?
            """, nextStatus.name(), timestamp(availableAt), truncate(error), timestamp(now), delivery.id());
        return getRequired(delivery.id());
    }

    /** Reconcile an ambiguous provider outcome; an explicit "not sent" requires a new key to resend. */
    @Transactional
    public DeliveryRecord resolveUnknown(UUID id, DeliveryResolution resolution, String providerMessageId) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(resolution, "resolution");
        List<DeliveryRecord> rows = jdbc.query("""
            select * from deliveries where id = ? and status = 'UNKNOWN' for update
            """, MAPPER, id);
        if (rows.isEmpty()) throw new IllegalStateException("Entrega desconhecida inexistente ou ja resolvida.");
        DeliveryRecord delivery = rows.getFirst();
        Instant now = clock.instant();
        if (resolution == DeliveryResolution.CONFIRMED_SENT) {
            validateProviderMessageId(providerMessageId);
            jdbc.update("""
                update deliveries set status = 'SENT', provider_message_id = ?, last_error = null, updated_at = ?
                where id = ?
                """, normalizeOptional(providerMessageId), timestamp(now), id);
        } else {
            jdbc.update("""
                update deliveries set status = 'FAILED',
                    last_error = 'Confirmado como nao enviado. Uma nova tentativa deve usar uma nova chave idempotente.',
                    updated_at = ? where id = ?
                """, timestamp(now), id);
        }
        return getRequired(delivery.id());
    }

    @Transactional(readOnly = true)
    public Optional<DeliveryRecord> find(UUID id) {
        return jdbc.query("select * from deliveries where id = ?", MAPPER, id).stream().findFirst();
    }

    /** Cancels only a delivery that has not started; an uncertain or completed send cannot be recalled. */
    @Transactional
    public void cancelBeforeSend(UUID id) {
        var rows = jdbc.query("select * from deliveries where id = ? for update", MAPPER, id);
        if (rows.isEmpty()) throw new NoSuchElementException("Entrega nao encontrada.");
        var delivery = rows.getFirst();
        if (delivery.status() == DeliveryStatus.FAILED) return;
        if (delivery.status() != DeliveryStatus.PENDING)
            throw new IllegalStateException("O envio do lembrete ja iniciou ou foi concluido; nao e possivel cancela-lo.");
        jdbc.update("""
            update deliveries set status = 'FAILED', last_error = 'Lembrete cancelado antes do envio.',
                updated_at = ? where id = ?
            """, timestamp(clock.instant()), id);
    }

    private Optional<DeliveryRecord> findByKey(String key) {
        return jdbc.query("select * from deliveries where idempotency_key = ?", MAPPER, key).stream().findFirst();
    }

    private DeliveryRecord lockClaim(UUID id, UUID claimToken) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(claimToken, "claimToken");
        List<DeliveryRecord> rows = jdbc.query("""
            select * from deliveries where id = ? and status = 'SENDING' and claim_token = ? for update
            """, MAPPER, id, claimToken);
        if (rows.isEmpty()) throw new IllegalStateException("Reserva de entrega inexistente, expirada ou encerrada.");
        return rows.getFirst();
    }

    private DeliveryRecord getRequired(UUID id) {
        return find(id).orElseThrow(() -> new NoSuchElementException("Entrega nao encontrada."));
    }

    private static boolean matches(DeliveryRecord saved, DeliverySubmission request) {
        return saved.channel().equals(request.channel().strip().toUpperCase(Locale.ROOT))
            && saved.recipient().equals(request.recipient().strip())
            && saved.content().equals(request.content())
            && Objects.equals(saved.replyMarkupJson(), request.replyMarkupJson())
            && Objects.equals(saved.expiresAt(), normalizedExpiry(request.expiresAt()));
    }

    private static void validate(DeliverySubmission request) {
        Objects.requireNonNull(request, "submission");
        if (request.idempotencyKey() == null || request.idempotencyKey().isBlank()
            || request.idempotencyKey().strip().length() > 200)
            throw new IllegalArgumentException("Chave idempotente deve ter de 1 a 200 caracteres.");
        if (request.channel() == null || !request.channel().strip().matches("[A-Za-z][A-Za-z0-9_.-]{0,39}"))
            throw new IllegalArgumentException("Canal de entrega invalido.");
        if (request.recipient() == null || request.recipient().isBlank() || request.recipient().strip().length() > 180)
            throw new IllegalArgumentException("Destinatario deve ter de 1 a 180 caracteres.");
        if (request.content() == null || request.content().isBlank()
            || request.content().getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_BYTES)
            throw new IllegalArgumentException("Conteudo vazio ou acima de 100 KB.");
        if (request.replyMarkupJson() != null && (request.replyMarkupJson().isBlank()
            || request.replyMarkupJson().length() > 10_000))
            throw new IllegalArgumentException("Teclado Telegram vazio ou acima de 10 KB.");
        if (request.maxAttempts() < 1 || request.maxAttempts() > MAX_ATTEMPTS)
            throw new IllegalArgumentException("Tentativas devem ficar entre 1 e 20.");
        if (request.expiresAt() != null && request.availableAt() != null
            && !request.expiresAt().isAfter(request.availableAt()))
            throw new IllegalArgumentException("Validade da entrega deve ser posterior ao agendamento.");
    }

    private static void validateProviderMessageId(String id) {
        if (id != null && id.strip().length() > MAX_PROVIDER_ID_LENGTH)
            throw new IllegalArgumentException("Identificador externo deve ter no maximo 200 caracteres.");
    }

    private static String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static Instant normalizedExpiry(Instant expiry) {
        return expiry == null ? null : expiry.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    private static String normalizeChannel(String channel) {
        if (channel == null) return null;
        if (!channel.strip().matches("[A-Za-z][A-Za-z0-9_.-]{0,39}"))
            throw new IllegalArgumentException("Canal de entrega invalido.");
        return channel.strip().toUpperCase(Locale.ROOT);
    }

    private static DeliveryRecord mapDelivery(ResultSet rs, int rowNum) throws SQLException {
        return new DeliveryRecord(rs.getObject("id", UUID.class), rs.getString("idempotency_key"),
            rs.getString("channel"), rs.getString("recipient"), rs.getString("content"), rs.getString("reply_markup_json"),
            DeliveryStatus.valueOf(rs.getString("status")), instant(rs, "available_at"),
            rs.getInt("attempt_count"), rs.getInt("max_attempts"), nullableInstant(rs, "locked_until"),
            rs.getObject("claim_token", UUID.class), rs.getString("provider_message_id"),
            rs.getString("last_error"), instant(rs, "created_at"), instant(rs, "updated_at"), nullableInstant(rs, "expires_at"));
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

    private static void requirePositive(Duration duration, String name) {
        if (duration == null || duration.isNegative() || duration.isZero())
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
