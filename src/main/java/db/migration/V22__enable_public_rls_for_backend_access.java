package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Enables database row security while preserving access for the trusted backend role. */
public class V22__enable_public_rls_for_backend_access extends BaseJavaMigration {
    @Override
    public Integer getChecksum() {
        return 20261024;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        if (!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) {
            return;
        }

        String backendRole;
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT current_user")) {
            result.next();
            backendRole = result.getString(1);
        }

        List<String> tables = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY tablename")) {
            while (result.next()) {
                tables.add(result.getString("tablename"));
            }
        }

        for (String table : tables) {
            String qualifiedTable = "public." + quoteIdentifier(table);
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE " + qualifiedTable + " ENABLE ROW LEVEL SECURITY");
                statement.execute("ALTER TABLE " + qualifiedTable + " FORCE ROW LEVEL SECURITY");
            }

            boolean policyExists;
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT EXISTS (SELECT 1 FROM pg_policies " +
                            "WHERE schemaname = 'public' AND tablename = ? " +
                            "AND policyname = 'gabinete_bot_backend_access')")) {
                statement.setString(1, table);
                try (ResultSet result = statement.executeQuery()) {
                    result.next();
                    policyExists = result.getBoolean(1);
                }
            }

            if (!policyExists) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("CREATE POLICY gabinete_bot_backend_access ON " + qualifiedTable +
                            " FOR ALL TO " + quoteIdentifier(backendRole) +
                            " USING (true) WITH CHECK (true)");
                }
            }
        }

        try (Statement statement = connection.createStatement()) {
            statement.execute("REVOKE ALL PRIVILEGES ON ALL TABLES IN SCHEMA public FROM anon, authenticated");
            statement.execute("REVOKE ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public FROM anon, authenticated");
            statement.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public " +
                    "REVOKE ALL ON TABLES FROM anon, authenticated");
            statement.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public " +
                    "REVOKE ALL ON SEQUENCES FROM anon, authenticated");
        }
    }

    private static String quoteIdentifier(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
