package br.com.gabinetedigital.finance;

import java.util.LinkedHashSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Explicit one-shot operator command for consolidating a backed-up finance workbook. */
@Component
@ConditionalOnExpression("'${app.finance.maintenance.mode:}' matches 'consolidate-summary|refresh-summary'")
public class FinanceSpreadsheetMaintenanceRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(FinanceSpreadsheetMaintenanceRunner.class);

    private final FinanceSpreadsheetConfigService config;
    private final ExpenseMetricsService metrics;
    private final GoogleFinanceSpreadsheetGateway spreadsheet;
    private final JdbcTemplate jdbc;

    public FinanceSpreadsheetMaintenanceRunner(FinanceSpreadsheetConfigService config,
            ExpenseMetricsService metrics, GoogleFinanceSpreadsheetGateway spreadsheet, JdbcTemplate jdbc) {
        this.config = config;
        this.metrics = metrics;
        this.spreadsheet = spreadsheet;
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        var target = config.get();
        if (!"READY".equals(target.status()) || target.spreadsheetId() == null)
            throw new IllegalStateException("A planilha de produção precisa estar configurada antes da consolidação.");
        if (!spreadsheet.singleSummaryEnabled())
            throw new IllegalStateException("Ative GOOGLE_SHEETS_SINGLE_SUMMARY antes da consolidação.");

        if (args.getOptionValues("app.finance.maintenance.mode").contains("refresh-summary")) {
            var expected = args.getOptionValues("app.finance.maintenance.spreadsheet-id");
            if (expected == null || !expected.equals(java.util.List.of(target.spreadsheetId())))
                throw new IllegalStateException("O ID esperado não corresponde à planilha configurada.");
            spreadsheet.refreshSummary(metrics::dashboard);
            log.info("Atualização do painel financeiro concluída.");
            return;
        }

        var synchronizedIds = new LinkedHashSet<>(jdbc.query("""
                select id from expenses where deleted_at is null and sheet_synced_at is not null order by id
                """, (rs, row) -> rs.getObject("id", java.util.UUID.class)));
        spreadsheet.consolidateIntoSummary(metrics.dashboard(), synchronizedIds);
        log.info("Consolidação financeira concluída para {} despesas sincronizadas.", synchronizedIds.size());
    }
}
