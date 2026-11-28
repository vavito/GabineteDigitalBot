package br.com.gabinetedigital.finance;

import db.migration.V33__standard_expense_categories;
import java.util.HashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Read-only post-migration check used by the catalog-only production maintenance command. */
@Component
@ConditionalOnProperty(prefix = "app.finance.maintenance", name = "mode", havingValue = "catalog-only")
public class FinanceCategoryCatalogMaintenanceRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(FinanceCategoryCatalogMaintenanceRunner.class);
    private final JdbcTemplate jdbc;

    public FinanceCategoryCatalogMaintenanceRunner(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public void run(ApplicationArguments args) {
        List<String> active = jdbc.queryForList(
            "select canonical_name from expense_categories where active=true order by canonical_name", String.class);
        var expected = new HashSet<>(V33__standard_expense_categories.STANDARD_CATEGORIES);
        if (!new HashSet<>(active).equals(expected) || active.size() != expected.size()) {
            throw new IllegalStateException("Catálogo ativo não corresponde exatamente às dez categorias padrão.");
        }
        log.info("Catálogo ativo validado: {} categorias padrão.", active.size());
    }
}
