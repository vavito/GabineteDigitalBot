package db.migration;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Installs the supported standard expense vocabulary without rewriting user catalog data. */
public class V33__standard_expense_categories extends BaseJavaMigration {
    public static final List<String> STANDARD_CATEGORIES = List.of(
        "Mercado", "Alimentação", "Moradia", "Veículo", "Transporte",
        "Saúde", "Compras pessoais", "Lazer", "Assinaturas", "Educação");

    @Override public Integer getChecksum() { return 2026112801; }

    @Override public void migrate(Context context) throws Exception {
        seedStandardCategories(context.getConnection());
    }

    /** Safe to re-run: existing equivalent active catalog entries retain their IDs. */
    public static void seedStandardCategories(Connection connection) throws SQLException {
        Map<UUID, Category> existing = readCatalog(connection);
        List<String> missing = new ArrayList<>();

        // Preflight the entire set before inserting anything. An inactive or ambiguous match
        // must be resolved by an operator rather than silently changing a user's catalog.
        for (String name : STANDARD_CATEGORIES) {
            String key = normalize(name);
            var matches = existing.values().stream()
                .filter(category -> key.equals(normalize(category.name())) || category.aliases().contains(key))
                .toList();
            if (matches.size() > 1) {
                throw new SQLException("Categoria padrão '" + name + "' conflita com nomes/aliases de "
                    + String.join(", ", matches.stream().map(Category::name).toList())
                    + "; esclareça a colisão antes de carregar o catálogo.");
            }
            if (matches.size() == 1) {
                Category match = matches.getFirst();
                if (!key.equals(normalize(match.name()))) {
                    throw new SQLException("O nome padrão '" + name + "' já é alias da categoria '"
                        + match.name() + "'; esclareça essa colisão antes de carregar o catálogo.");
                }
                if (!match.active()) {
                    throw new SQLException("Categoria padrão '" + name + "' corresponde à categoria inativa '"
                        + match.name() + "'; ela não foi reativada. Esclareça antes de carregar o catálogo.");
                }
                continue;
            }

            UUID stableId = UUID.nameUUIDFromBytes(
                ("expense-category-v1:" + name).getBytes(StandardCharsets.UTF_8));
            Category idCollision = existing.get(stableId);
            if (idCollision != null) {
                throw new SQLException("O ID estável da categoria padrão '" + name
                    + "' já pertence a '" + idCollision.name() + "'; esclareça antes de carregar o catálogo.");
            }
            missing.add(name);
        }

        for (String name : missing) {
            UUID id = UUID.nameUUIDFromBytes(("expense-category-v1:" + name).getBytes(StandardCharsets.UTF_8));
            try (PreparedStatement insert = connection.prepareStatement("""
                    insert into expense_categories(id,canonical_name,active,created_at,updated_at)
                    values(?,?,true,current_timestamp,current_timestamp)
                    """)) {
                insert.setObject(1, id);
                insert.setString(2, name);
                insert.executeUpdate();
            }
            try (PreparedStatement alias = connection.prepareStatement("""
                    insert into expense_category_aliases(category_id,alias,normalized_alias)
                    values(?,?,?)
                    """)) {
                alias.setObject(1, id);
                alias.setString(2, name);
                alias.setString(3, normalize(name));
                alias.executeUpdate();
            }
        }
    }

    private static Map<UUID, Category> readCatalog(Connection connection) throws SQLException {
        Map<UUID, Category> result = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                select c.id,c.canonical_name,c.active,a.normalized_alias
                from expense_categories c
                left join expense_category_aliases a on a.category_id=c.id
                order by c.canonical_name,c.id
                """); ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                UUID id = rows.getObject("id", UUID.class);
                Category previous = result.get(id);
                List<String> aliases = previous == null ? new ArrayList<>() : previous.aliases();
                String alias = rows.getString("normalized_alias");
                if (alias != null && !aliases.contains(alias)) aliases.add(alias);
                result.put(id, new Category(id, rows.getString("canonical_name"), rows.getBoolean("active"), aliases));
            }
        }
        return result;
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
            .replaceAll("(?U)\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    private record Category(UUID id, String name, boolean active, List<String> aliases) {}
}
