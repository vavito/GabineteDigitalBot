package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V32__expense_category_confirmations extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        try (var sql = context.getConnection().createStatement()) {
            sql.execute("""
                create table expense_category_confirmations (
                    conversation_id uuid primary key references conversations(id),
                    user_id bigint not null,
                    expense_json text not null,
                    expires_at timestamp with time zone not null,
                    confirmation_id uuid
                )
                """);
            if ("PostgreSQL".equalsIgnoreCase(context.getConnection().getMetaData().getDatabaseProductName())) {
                sql.execute("alter table expense_category_confirmations enable row level security");
                sql.execute("alter table expense_category_confirmations force row level security");
                sql.execute("create policy trusted_backend on expense_category_confirmations to current_user using (true) with check (true)");
            }
        }
    }
}
