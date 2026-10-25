package db.migration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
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

        String backendRole = currentRole(connection);
        for (TablePolicyState table : publicTables(connection)) {
            String qualifiedTable = "public." + quoteIdentifier(table.name());
            try (Statement statement = connection.createStatement()) {
                if (!table.rlsEnabled()) {
                    statement.execute("ALTER TABLE " + qualifiedTable + " ENABLE ROW LEVEL SECURITY");
                }
                if (!table.rlsForced()) {
                    statement.execute("ALTER TABLE " + qualifiedTable + " FORCE ROW LEVEL SECURITY");
                }
                if (!table.backendPolicyExists()) {
                    statement.execute("CREATE POLICY gabinete_bot_backend_access ON " + qualifiedTable +
                            " FOR ALL TO " + quoteIdentifier(backendRole) +
                            " USING (true) WITH CHECK (true)");
                }
            }
        }

        if (!hasRole(connection, "anon") || !hasRole(connection, "authenticated")) {
            return;
        }

        try (Statement statement = connection.createStatement()) {
            if (hasPublicTablePrivileges(connection)) {
                statement.execute("REVOKE ALL PRIVILEGES ON ALL TABLES IN SCHEMA public FROM anon, authenticated");
            }
            if (hasPublicSequencePrivileges(connection)) {
                statement.execute("REVOKE ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public FROM anon, authenticated");
            }
            if (hasPublicDefaultPrivileges(connection)) {
                statement.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public " +
                        "REVOKE ALL ON TABLES FROM anon, authenticated");
                statement.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public " +
                        "REVOKE ALL ON SEQUENCES FROM anon, authenticated");
            }
        }
    }

    private static String currentRole(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT current_user")) {
            result.next();
            return result.getString(1);
        }
    }

    private static List<TablePolicyState> publicTables(Connection connection) throws SQLException {
        String sql = "SELECT c.relname, c.relrowsecurity, c.relforcerowsecurity, " +
                "EXISTS (SELECT 1 FROM pg_policies p WHERE p.schemaname = 'public' " +
                "AND p.tablename = c.relname AND p.policyname = 'gabinete_bot_backend_access') " +
                "FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace " +
                "WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') ORDER BY c.relname";
        List<TablePolicyState> tables = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                tables.add(new TablePolicyState(
                        result.getString(1), result.getBoolean(2), result.getBoolean(3), result.getBoolean(4)));
            }
        }
        return tables;
    }

    private static boolean hasRole(Connection connection, String role) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = ?)")) {
            statement.setString(1, role);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getBoolean(1);
            }
        }
    }

    private static boolean hasPublicTablePrivileges(Connection connection) throws SQLException {
        String sql = "SELECT EXISTS (SELECT 1 FROM pg_class c " +
                "JOIN pg_namespace n ON n.oid = c.relnamespace " +
                "WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') AND (" +
                tablePrivileges("anon") + " OR " + tablePrivileges("authenticated") + "))";
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getBoolean(1);
        }
    }

    private static String tablePrivileges(String role) {
        String[] privileges = {"SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN"};
        List<String> checks = new ArrayList<>();
        for (String privilege : privileges) {
            checks.add("has_table_privilege('" + role + "', c.oid, '" + privilege + "')");
        }
        return "(" + String.join(" OR ", checks) + ")";
    }

    private static boolean hasPublicSequencePrivileges(Connection connection) throws SQLException {
        String sql = "SELECT EXISTS (SELECT 1 FROM pg_class c " +
                "JOIN pg_namespace n ON n.oid = c.relnamespace " +
                "WHERE n.nspname = 'public' AND c.relkind = 'S' AND (" +
                "has_sequence_privilege('anon', c.oid, 'USAGE') OR " +
                "has_sequence_privilege('anon', c.oid, 'SELECT') OR " +
                "has_sequence_privilege('anon', c.oid, 'UPDATE') OR " +
                "has_sequence_privilege('authenticated', c.oid, 'USAGE') OR " +
                "has_sequence_privilege('authenticated', c.oid, 'SELECT') OR " +
                "has_sequence_privilege('authenticated', c.oid, 'UPDATE')))";
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getBoolean(1);
        }
    }

    private static boolean hasPublicDefaultPrivileges(Connection connection) throws SQLException {
        String sql = "SELECT EXISTS (SELECT 1 FROM pg_default_acl d " +
                "CROSS JOIN LATERAL aclexplode(d.defaclacl) acl " +
                "JOIN pg_roles grantee ON grantee.oid = acl.grantee " +
                "WHERE d.defaclrole = (SELECT oid FROM pg_roles WHERE rolname = current_user) " +
                "AND d.defaclnamespace = 'public'::regnamespace AND d.defaclobjtype IN ('r', 'S') " +
                "AND grantee.rolname IN ('anon', 'authenticated'))";
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getBoolean(1);
        }
    }

    private static String quoteIdentifier(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private record TablePolicyState(
            String name, boolean rlsEnabled, boolean rlsForced, boolean backendPolicyExists) { }
}
