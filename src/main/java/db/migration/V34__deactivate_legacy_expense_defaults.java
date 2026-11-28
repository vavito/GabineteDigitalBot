package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Retires the four V28 fallback defaults while preserving their identities and history. */
public class V34__deactivate_legacy_expense_defaults extends BaseJavaMigration {
    public static final List<String> LEGACY_DEFAULTS = List.of("Impostos", "Outros", "Serviços", "Trabalho");

    @Override public Integer getChecksum() { return 2026112802; }

    @Override public void migrate(Context context) throws Exception {
        deactivateLegacyDefaults(context.getConnection());
    }

    /** Only V28's stable fallback IDs are changed; user-created category IDs are untouched. */
    public static void deactivateLegacyDefaults(Connection connection) throws Exception {
        try (PreparedStatement update = connection.prepareStatement("""
                update expense_categories
                   set active=false, updated_at=current_timestamp
                 where id=? and canonical_name=? and active=true
                """)) {
            for (String name : LEGACY_DEFAULTS) {
                UUID v28Id = UUID.nameUUIDFromBytes(("expense-category-v1:" + name).getBytes(StandardCharsets.UTF_8));
                update.setObject(1, v28Id);
                update.setString(2, name);
                update.addBatch();
            }
            update.executeBatch();
        }
    }
}
