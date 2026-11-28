package db.migration;

import java.util.List;
import org.flywaydb.core.api.migration.*;

/** Applies the backend-only database policy to financial tables introduced after V22. */
public class V29__protect_finance_catalog_and_operations extends BaseJavaMigration {
    @Override public Integer getChecksum() {return 2026111301;}
    @Override public void migrate(Context context) throws Exception {
        var connection=context.getConnection();
        if(!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName()))return;
        String role;
        try(var statement=connection.createStatement();var rows=statement.executeQuery("select current_user")) {rows.next();role=rows.getString(1);}
        for(String table:List.of("expense_categories","expense_category_aliases","finance_spreadsheet_user_tabs",
            "finance_spreadsheet_sync_operations","finance_spreadsheet_sync_leases","finance_spreadsheet_edit_operations")) {
            String target="public.\""+table+"\"";
            try(var statement=connection.createStatement()) {
                statement.execute("alter table "+target+" enable row level security");
                statement.execute("alter table "+target+" force row level security");
                statement.execute("create policy gabinete_bot_backend_access on "+target+" for all to \""+role.replace("\"","\"\"")+"\" using(true) with check(true)");
                for(String untrusted:List.of("anon","authenticated")) {
                    boolean exists;
                    try(var query=connection.prepareStatement("select exists(select 1 from pg_roles where rolname=?)")) {
                        query.setString(1,untrusted);try(var rows=query.executeQuery()){rows.next();exists=rows.getBoolean(1);}
                    }
                    if(exists)statement.execute("revoke all privileges on table "+target+" from \""+untrusted+"\"");
                }
            }
        }
    }
}
