package br.com.gabinetedigital.finance;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Durable state for approved edits to user-defined spreadsheet tabs. */
@Service
public class FinanceSpreadsheetEditOperationService {
    private static final Duration LEASE = Duration.ofMinutes(5);
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public FinanceSpreadsheetEditOperationService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional
    public void register(UUID actionId, GoogleFinanceSpreadsheetGateway.SpreadsheetEditPrecondition precondition) {
        if (actionId == null || precondition == null || precondition.snapshotSha256() == null
            || precondition.snapshot() == null)
            throw new IllegalArgumentException("Pré-condição da edição financeira ausente.");
        String preconditionJson;
        try { preconditionJson = mapper.writeValueAsString(precondition); }
        catch (Exception failure) { throw new IllegalStateException("Não foi possível guardar a pré-condição da aba."); }
        Instant now = Instant.now();
        jdbc.update("""
            insert into finance_spreadsheet_edit_operations
                (action_id, precondition_json, precondition_sha256, status, created_at, updated_at)
            values (?, ?, ?, 'PENDING', ?, ?)
            on conflict (action_id) do nothing
            """, actionId, preconditionJson, precondition.snapshotSha256(),
            Timestamp.from(now), Timestamp.from(now));
        List<EditOperation> rows = jdbc.query("""
            select precondition_json, precondition_sha256 from finance_spreadsheet_edit_operations
            where action_id = ?
            """, (rs, row) -> new EditOperation("PENDING", rs.getString("precondition_json"),
                rs.getString("precondition_sha256")), actionId);
        if (rows.isEmpty() || !rows.getFirst().preconditionSha256().equals(precondition.snapshotSha256())
            || !rows.getFirst().preconditionJson().equals(preconditionJson))
            throw new IllegalStateException("O identificador da proposta já está ligado a outro estado da planilha.");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public EditOperation begin(UUID actionId) {
        List<EditOperation> rows = jdbc.query("""
            select status, precondition_json, precondition_sha256, locked_until
            from finance_spreadsheet_edit_operations where action_id = ? for update
            """, (rs, row) -> new EditOperation(rs.getString("status"), rs.getString("precondition_json"),
                rs.getString("precondition_sha256"), rs.getTimestamp("locked_until") == null ? null
                    : rs.getTimestamp("locked_until").toInstant()), actionId);
        if (rows.isEmpty()) throw new IllegalStateException("A pré-condição desta edição não foi persistida.");
        EditOperation current = rows.getFirst();
        Instant now = Instant.now();
        if ("PENDING".equals(current.status())) {
            jdbc.update("""
                update finance_spreadsheet_edit_operations set status = 'APPLYING', locked_until = ?, updated_at = ?
                where action_id = ? and status = 'PENDING'
                """, Timestamp.from(now.plus(LEASE)), Timestamp.from(now), actionId);
            return current.withStatus("APPLYING");
        }
        if ("APPLYING".equals(current.status()) && current.lockedUntil() != null
            && !current.lockedUntil().isAfter(now)) {
            jdbc.update("""
                update finance_spreadsheet_edit_operations
                set status = 'UNKNOWN', locked_until = null,
                    last_error = 'A execução anterior expirou sem registrar o resultado.', updated_at = ?
                where action_id = ? and status = 'APPLYING'
                """, Timestamp.from(now), actionId);
            return current.withStatus("UNKNOWN");
        }
        return current;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finish(UUID actionId, String status, String error) {
        if (!List.of("PENDING", "VERIFIED", "UNKNOWN", "CONFLICT").contains(status))
            throw new IllegalArgumentException("Resultado da edição financeira inválido.");
        int changed = jdbc.update("""
            update finance_spreadsheet_edit_operations
            set status = ?, locked_until = null, last_error = ?, updated_at = ?
            where action_id = ? and status = 'APPLYING'
            """, status, error == null ? null : error.substring(0, Math.min(2000, error.length())),
            Timestamp.from(Instant.now()), actionId);
        if (changed != 1)
            throw new IllegalStateException("A reserva da edição expirou antes de confirmar o resultado.");
    }

    /** A recovered approval may inspect a committed outcome, but must never start a new write. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public EditOperation recover(UUID actionId) {
        var rows=jdbc.query("""
            select status, precondition_json, precondition_sha256, locked_until
            from finance_spreadsheet_edit_operations where action_id = ? for update
            """,(rs,row)->new EditOperation(rs.getString("status"),rs.getString("precondition_json"),
                rs.getString("precondition_sha256"),rs.getTimestamp("locked_until")==null?null:
                    rs.getTimestamp("locked_until").toInstant()),actionId);
        if(rows.isEmpty())throw new IllegalStateException("A operação aprovada não foi encontrada.");
        EditOperation current=rows.getFirst();
        if("APPLYING".equals(current.status()) && current.lockedUntil()!=null
            && !current.lockedUntil().isAfter(Instant.now())) {
            jdbc.update("""
                update finance_spreadsheet_edit_operations set status='UNKNOWN', locked_until=null,
                    last_error='Execução interrompida antes de confirmar o resultado.', updated_at=now()
                where action_id=? and status='APPLYING'
                """,actionId);
            return current.withStatus("UNKNOWN");
        }
        return current;
    }

    public record EditOperation(String status, String preconditionJson, String preconditionSha256,
                                Instant lockedUntil, boolean claimed) {
        public EditOperation(String status, String preconditionJson, String preconditionSha256) {
            this(status, preconditionJson, preconditionSha256, null, false);
        }
        public EditOperation(String status, String preconditionJson, String preconditionSha256, Instant lockedUntil) {
            this(status, preconditionJson, preconditionSha256, lockedUntil, false);
        }
        EditOperation withStatus(String next) {
            return new EditOperation(next, preconditionJson, preconditionSha256, lockedUntil, "APPLYING".equals(next));
        }
    }
}
