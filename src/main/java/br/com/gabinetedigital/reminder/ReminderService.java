package br.com.gabinetedigital.reminder;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import br.com.gabinetedigital.delivery.DeliveryService;

/** Stores one-time reminders in their local clock time and resolves them using a named time zone. */
@Service
public class ReminderService {
    private static final int PAGE_SIZE = 50;
    private static final RowMapper<ReminderRecord> MAPPER = ReminderService::mapReminder;

    private final JdbcTemplate jdbc;
    private final Clock clock = Clock.systemUTC();
    private final ZoneId defaultZone;
    private final DeliveryService deliveries;

    public ReminderService(JdbcTemplate jdbc, DeliveryService deliveries,
                           @Value("${app.reminders.time-zone:America/Sao_Paulo}") String defaultTimeZone) {
        this.jdbc = jdbc;
        this.deliveries = deliveries;
        this.defaultZone = ZoneId.of(defaultTimeZone);
    }

    /** Repeated request IDs return the same row only when all reminder details match. */
    @Transactional
    public ReminderRecord create(CreateReminder request) {
        validate(request);
        ZoneId zone = resolveZone(request.timeZone());
        List<Integer> guard = jdbc.query("""
            select id from reminder_idempotency_guard where id = 1 for update
            """, (rs, rowNum) -> rs.getInt("id"));
        if (guard.isEmpty()) throw new IllegalStateException("Protecao de idempotencia nao inicializada.");

        Optional<ReminderRecord> existing = find(request.requestId());
        if (existing.isPresent()) {
            ReminderRecord saved = existing.get();
            if (!matches(saved, request, zone))
                throw new IllegalStateException("Identificador do lembrete ja usado para outros dados.");
            return saved;
        }

        ZoneOffset offset = resolveOffset(request.dueAt(), zone);
        Instant dueInstant = request.dueAt().toInstant(offset);
        if (!dueInstant.isAfter(clock.instant()))
            throw new IllegalArgumentException("O horario do lembrete deve estar no futuro.");

        Instant now = clock.instant();
        jdbc.update("""
            insert into reminders
                (id, description, due_at_local, time_zone, due_at, status, created_at, updated_at)
            values (?, ?, ?, ?, ?, 'SCHEDULED', ?, ?)
            """, request.requestId(), request.description().strip(), Timestamp.valueOf(request.dueAt()),
            zone.getId(), Timestamp.from(dueInstant), Timestamp.from(now), Timestamp.from(now));
        return getRequired(request.requestId());
    }

    @Transactional(readOnly = true)
    public Optional<ReminderRecord> find(UUID id) {
        Objects.requireNonNull(id, "id");
        return jdbc.query("select * from reminders where id = ?", MAPPER, id).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public List<ReminderRecord> list(ReminderStatus status, int page) {
        if (page < 0 || page > 1_000_000) throw new IllegalArgumentException("Pagina fora do limite permitido.");
        int offset = Math.multiplyExact(page, PAGE_SIZE);
        if (status == null) {
            return jdbc.query("""
                select * from reminders order by due_at, id limit ? offset ?
                """, MAPPER, PAGE_SIZE, offset);
        }
        return jdbc.query("""
            select * from reminders where status = ? order by due_at, id limit ? offset ?
            """, MAPPER, status.name(), PAGE_SIZE, offset);
    }

    @Transactional
    public ReminderRecord cancel(UUID id) {
        Objects.requireNonNull(id, "id");
        List<ReminderRecord> rows = jdbc.query("select * from reminders where id = ? for update", MAPPER, id);
        if (rows.isEmpty()) throw new NoSuchElementException("Lembrete nao encontrado.");
        ReminderRecord reminder = rows.getFirst();
        if (reminder.status() == ReminderStatus.CANCELLED) return reminder;
        jdbc.query("""
            select delivery_id from telegram_scheduled_notifications
            where source_type = 'REMINDER' and source_id = ? and delivery_id is not null
            """, (rs, row) -> rs.getObject("delivery_id", UUID.class), id).forEach(deliveries::cancelBeforeSend);
        jdbc.update("update reminders set status = 'CANCELLED', updated_at = ? where id = ?",
            Timestamp.from(clock.instant()), id);
        return getRequired(id);
    }

    private ReminderRecord getRequired(UUID id) {
        return find(id).orElseThrow(() -> new NoSuchElementException("Lembrete nao encontrado."));
    }

    private ZoneId resolveZone(String requestedZone) {
        if (requestedZone == null || requestedZone.isBlank()) return defaultZone;
        if (requestedZone.strip().length() > 100) throw new IllegalArgumentException("Fuso horario invalido.");
        try {
            return ZoneId.of(requestedZone.strip());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Fuso horario invalido.");
        }
    }

    private static ZoneOffset resolveOffset(LocalDateTime localDateTime, ZoneId zone) {
        List<ZoneOffset> offsets = zone.getRules().getValidOffsets(localDateTime);
        if (offsets.isEmpty())
            throw new IllegalArgumentException("Esse horario local nao existe por causa da mudanca de fuso.");
        // During an overlap, choose the earlier offset so the reminder fires on the first matching clock time.
        return offsets.getFirst();
    }

    private static boolean matches(ReminderRecord saved, CreateReminder request, ZoneId zone) {
        return saved.description().equals(request.description().strip())
            && saved.dueAt().equals(request.dueAt())
            && saved.timeZone().equals(zone.getId());
    }

    private static void validate(CreateReminder request) {
        Objects.requireNonNull(request, "request");
        if (request.requestId() == null) throw new IllegalArgumentException("Identificador do lembrete obrigatorio.");
        if (request.description() == null || request.description().isBlank() || request.description().strip().length() > 500)
            throw new IllegalArgumentException("Descricao deve ter de 1 a 500 caracteres.");
        if (request.dueAt() == null) throw new IllegalArgumentException("Data e hora do lembrete obrigatorias.");
    }

    private static ReminderRecord mapReminder(ResultSet rs, int rowNum) throws SQLException {
        return new ReminderRecord(rs.getObject("id", UUID.class), rs.getString("description"),
            rs.getObject("due_at_local", LocalDateTime.class), rs.getString("time_zone"),
            ReminderStatus.valueOf(rs.getString("status")),
            rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }
}
