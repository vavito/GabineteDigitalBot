package br.com.gabinetedigital.finance;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FinanceSpreadsheetConfigService {
    private static final RowMapper<Config> MAPPER = FinanceSpreadsheetConfigService::map;
    private final JdbcTemplate jdbc;

    public FinanceSpreadsheetConfigService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Config get() {
        return jdbc.query("select * from finance_spreadsheet_config where id = 1", MAPPER).stream()
            .findFirst().orElseThrow(() -> new IllegalStateException("Configuração da planilha financeira ausente."));
    }

    @Transactional(readOnly = true)
    public Optional<UserDefinedTab> userDefinedTab(String spreadsheetId, int sheetId) {
        return jdbc.query("""
            select title from finance_spreadsheet_user_tabs where spreadsheet_id = ? and sheet_id = ?
            """, (rs, row) -> new UserDefinedTab(spreadsheetId, sheetId, rs.getString("title")),
            spreadsheetId, sheetId).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public Optional<UserDefinedTab> userDefinedTabByTitle(String spreadsheetId, String title) {
        return jdbc.query("""
            select sheet_id, title from finance_spreadsheet_user_tabs
            where spreadsheet_id = ? and lower(title) = lower(?)
            """, (rs, row) -> new UserDefinedTab(spreadsheetId, rs.getInt("sheet_id"), rs.getString("title")),
            spreadsheetId, title).stream().findFirst();
    }

    @Transactional
    public void registerUserDefinedTab(String spreadsheetId, int sheetId, String title) {
        if (spreadsheetId == null || spreadsheetId.isBlank() || sheetId < 0 || title == null || title.isBlank())
            throw new IllegalArgumentException("Identidade da aba livre inválida.");
        Instant now = Instant.now();
        int changed = jdbc.update("""
            insert into finance_spreadsheet_user_tabs (spreadsheet_id, sheet_id, title, created_at, updated_at)
            values (?, ?, ?, ?, ?)
            on conflict (spreadsheet_id, sheet_id) do update
                set title = excluded.title, updated_at = excluded.updated_at
                where finance_spreadsheet_user_tabs.title = excluded.title
            """, spreadsheetId, sheetId, title, Timestamp.from(now), Timestamp.from(now));
        if (changed != 1)
            throw new IllegalStateException("O ID da aba já está registrado com outro papel ou nome.");
    }

    /** Records an observed external rename, then makes the caller prepare a fresh proposal. */
    @Transactional
    public void observeUserDefinedTabRename(String spreadsheetId, int sheetId, String title) {
        jdbc.update("""
            update finance_spreadsheet_user_tabs set title = ?, updated_at = ?
            where spreadsheet_id = ? and sheet_id = ? and title <> ?
            """, title, Timestamp.from(Instant.now()), spreadsheetId, sheetId, title);
    }

    @Transactional
    public void confirmUserDefinedTabRename(String spreadsheetId, int sheetId, String expectedTitle, String title) {
        int changed = jdbc.update("""
            update finance_spreadsheet_user_tabs set title = ?, updated_at = ?
            where spreadsheet_id = ? and sheet_id = ? and title = ?
            """, title, Timestamp.from(Instant.now()), spreadsheetId, sheetId, expectedTitle);
        if (changed != 1)
            throw new IllegalStateException("O registro da aba mudou durante a renomeação; requer conferência.");
    }

    @Transactional
    public void removeUserDefinedTab(String spreadsheetId, int sheetId) {
        jdbc.update("delete from finance_spreadsheet_user_tabs where spreadsheet_id = ? and sheet_id = ?",
            spreadsheetId, sheetId);
    }

    @Transactional
    public SyncReservation reserveExpenseSync(String spreadsheetId, UUID expenseId, String categoryKey,
                                              String payloadSha256) {
        Instant now = Instant.now();
        UUID operationId = UUID.nameUUIDFromBytes((spreadsheetId + ":" + expenseId)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        jdbc.update("""
            insert into finance_spreadsheet_sync_operations
                (operation_id, spreadsheet_id, expense_id, category_key, payload_sha256, status,
                 attempt_count, created_at, updated_at)
            values (?, ?, ?, ?, ?, 'PENDING', 0, ?, ?)
            on conflict (spreadsheet_id, expense_id) do nothing
            """, operationId, spreadsheetId, expenseId, categoryKey, payloadSha256,
            Timestamp.from(now), Timestamp.from(now));
        var existing = jdbc.query("""
            select * from finance_spreadsheet_sync_operations
            where spreadsheet_id = ? and expense_id = ? for update
            """, (rs, row) -> new SyncOperation(rs.getObject("operation_id", UUID.class),
                rs.getString("payload_sha256"), rs.getString("status"), rs.getString("tab_name"),
                rs.getObject("claim_token", UUID.class), nullableInstant(rs.getTimestamp("locked_until"))),
            spreadsheetId, expenseId).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("A operação de sincronização não foi persistida."));
        if (!existing.payloadSha256().equals(payloadSha256)) {
            return new SyncReservation(existing.id(), null, SyncDisposition.CONFLICT, existing.tabName());
        }

        boolean reconciliationOnly = !"PENDING".equals(existing.status());
        if ("APPLYING".equals(existing.status()) && existing.lockedUntil() != null
            && existing.lockedUntil().isAfter(now))
            return new SyncReservation(existing.id(), null, SyncDisposition.BUSY, existing.tabName());
        if ("CONFLICT".equals(existing.status()))
            return new SyncReservation(existing.id(), null, SyncDisposition.CONFLICT, existing.tabName());

        UUID claimToken = UUID.randomUUID();
        Instant lockedUntil = now.plus(java.time.Duration.ofMinutes(10));
        List<String> resources = List.of("sheet:" + spreadsheetId + ":category:" + categoryKey,
            "sheet:" + spreadsheetId + ":expense:" + expenseId).stream().sorted().toList();
        for (String resource : resources) {
            int claimed = jdbc.update("""
                insert into finance_spreadsheet_sync_leases (resource_key, claim_token, locked_until)
                values (?, ?, ?)
                on conflict (resource_key) do update
                    set claim_token = excluded.claim_token, locked_until = excluded.locked_until
                    where finance_spreadsheet_sync_leases.locked_until <= ?
                """, resource, claimToken, Timestamp.from(lockedUntil), Timestamp.from(now));
            if (claimed != 1) {
                jdbc.update("delete from finance_spreadsheet_sync_leases where claim_token = ?", claimToken);
                return new SyncReservation(existing.id(), null, SyncDisposition.BUSY, existing.tabName());
            }
        }
        int changed = jdbc.update("""
            update finance_spreadsheet_sync_operations
            set status = 'APPLYING', claim_token = ?, locked_until = ?, attempt_count = attempt_count + 1,
                updated_at = ?
            where operation_id = ?
            """, claimToken, Timestamp.from(lockedUntil), Timestamp.from(now), existing.id());
        if (changed != 1) throw new IllegalStateException("Não foi possível reservar a sincronização financeira.");
        return new SyncReservation(existing.id(), claimToken,
            reconciliationOnly ? SyncDisposition.RECONCILE_ONLY : SyncDisposition.WRITE_ALLOWED, existing.tabName());
    }

    @Transactional
    public void finishExpenseSync(UUID operationId, UUID claimToken, String status, String tabName, String error) {
        if (!Set.of("VERIFIED", "APPLIED_UNVERIFIED", "UNKNOWN", "CONFLICT").contains(status))
            throw new IllegalArgumentException("Resultado da sincronização inválido.");
        int changed = jdbc.update("""
            update finance_spreadsheet_sync_operations
            set status = ?, tab_name = coalesce(?, tab_name), claim_token = null, locked_until = null,
                last_error = ?, updated_at = ?
            where operation_id = ? and status = 'APPLYING' and claim_token = ?
            """, status, tabName, error == null ? null : error.substring(0, Math.min(2000, error.length())),
            Timestamp.from(Instant.now()), operationId, claimToken);
        if (changed != 1)
            throw new IllegalStateException("A reserva da sincronização expirou antes de registrar o resultado.");
        jdbc.update("delete from finance_spreadsheet_sync_leases where claim_token = ?", claimToken);
    }

    @Transactional
    public void releaseExpenseSyncForRetry(UUID operationId, UUID claimToken, String error) {
        int changed = jdbc.update("""
            update finance_spreadsheet_sync_operations
            set status = 'PENDING', claim_token = null, locked_until = null, last_error = ?, updated_at = ?
            where operation_id = ? and status = 'APPLYING' and claim_token = ?
            """, error == null ? null : error.substring(0, Math.min(2000, error.length())),
            Timestamp.from(Instant.now()), operationId, claimToken);
        if (changed != 1)
            throw new IllegalStateException("A reserva da sincronização expirou antes da liberação segura.");
        jdbc.update("delete from finance_spreadsheet_sync_leases where claim_token = ?", claimToken);
    }

    /** Shares the spreadsheet/category/expense fences used by export before mutating a remote row. */
    @Transactional
    public boolean claimMutationLease(String spreadsheetId,UUID expenseId,List<String> categoryKeys,UUID claimToken) {
        Instant now=Instant.now();Instant until=now.plus(java.time.Duration.ofMinutes(10));
        var resources=new java.util.ArrayList<String>();
        resources.add("sheet:"+spreadsheetId+":expense:"+expenseId);
        for(String key:categoryKeys)if(key!=null&&!key.isBlank())resources.add("sheet:"+spreadsheetId+":category:"+key);
        for(String resource:resources.stream().distinct().sorted().toList()) {
            int claimed=jdbc.update("""
                insert into finance_spreadsheet_sync_leases(resource_key,claim_token,locked_until) values(?,?,?)
                on conflict(resource_key) do update set claim_token=excluded.claim_token,locked_until=excluded.locked_until
                where finance_spreadsheet_sync_leases.locked_until<=?
                """,resource,claimToken,Timestamp.from(until),Timestamp.from(now));
            if(claimed!=1){jdbc.update("delete from finance_spreadsheet_sync_leases where claim_token=?",claimToken);return false;}
        }
        return true;
    }

    @Transactional
    public void releaseMutationLease(UUID claimToken) {
        jdbc.update("delete from finance_spreadsheet_sync_leases where claim_token=?",claimToken);
    }

    private static Instant nullableInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record UserDefinedTab(String spreadsheetId, int sheetId, String title) {}
    public record SyncOperation(UUID id, String payloadSha256, String status, String tabName,
                                UUID claimToken, Instant lockedUntil) {}
    public enum SyncDisposition { WRITE_ALLOWED, RECONCILE_ONLY, BUSY, CONFLICT }
    public record SyncReservation(UUID operationId, UUID claimToken, SyncDisposition disposition, String tabName) {}

    @Transactional
    public Config beginCreate() {
        Config config = jdbc.query("select * from finance_spreadsheet_config where id = 1 for update", MAPPER).stream()
            .findFirst().orElseThrow(() -> new IllegalStateException("Configuração da planilha financeira ausente."));
        if (config.status().equals("READY") || config.status().equals("CONFIGURING")) return config;
        if (!config.status().equals("NOT_CREATED"))
            throw new IllegalStateException("A criação da planilha está inconclusiva; requer conferência antes de repetir.");
        jdbc.update("update finance_spreadsheet_config set status = 'CREATING', updated_at = ? where id = 1",
            Timestamp.from(Instant.now()));
        return new Config("CREATING", null, null);
    }

    @Transactional
    public void recordCreated(String spreadsheetId, String spreadsheetUrl) {
        if (spreadsheetId == null || spreadsheetId.isBlank() || spreadsheetUrl == null || spreadsheetUrl.isBlank())
            throw new IllegalArgumentException("Identificação da planilha inválida.");
        jdbc.update("""
            update finance_spreadsheet_config
            set status = 'CONFIGURING', spreadsheet_id = ?, spreadsheet_url = ?, updated_at = ?
            where id = 1 and status = 'CREATING'
            """, spreadsheetId, spreadsheetUrl, Timestamp.from(Instant.now()));
    }

    @Transactional
    public void markReady(String spreadsheetId) {
        jdbc.update("""
            update finance_spreadsheet_config set status = 'READY', updated_at = ?
            where id = 1 and spreadsheet_id = ? and status = 'CONFIGURING'
            """, Timestamp.from(Instant.now()), spreadsheetId);
    }

    @Transactional
    public void markUnknown() {
        jdbc.update("""
            update finance_spreadsheet_config
            set status = 'UNKNOWN', spreadsheet_id = null, spreadsheet_url = null, updated_at = ?
            where id = 1 and status = 'CREATING'
            """, Timestamp.from(Instant.now()));
    }

    private static Config map(ResultSet rs, int row) throws SQLException {
        return new Config(rs.getString("status"), rs.getString("spreadsheet_id"), rs.getString("spreadsheet_url"));
    }

    public record Config(String status, String spreadsheetId, String spreadsheetUrl) {}
}
