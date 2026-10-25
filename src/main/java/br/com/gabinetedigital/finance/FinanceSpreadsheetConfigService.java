package br.com.gabinetedigital.finance;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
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
