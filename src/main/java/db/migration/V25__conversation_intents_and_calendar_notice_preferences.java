package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V25__conversation_intents_and_calendar_notice_preferences extends BaseJavaMigration {
    @Override public void migrate(Context context) throws Exception {
        try(var sql=context.getConnection().createStatement()) {
            sql.execute("""
                create table conversation_intents (
                    conversation_id uuid primary key references conversations(id),
                    state_json text not null, source_request_id uuid not null,
                    updated_at timestamp with time zone not null, expires_at timestamp with time zone not null
                )
                """);
            sql.execute("create index conversation_intents_expiry_idx on conversation_intents(expires_at)");
            sql.execute("create index pending_actions_source_request_idx on pending_actions(source_request_id,created_at)");
            sql.execute("""
                create table calendar_notice_preferences (
                    calendar_id varchar(300) not null, event_id varchar(300) not null,
                    minutes_before integer not null check (minutes_before between 0 and 10080),
                    created_at timestamp with time zone not null,
                    primary key (calendar_id,event_id)
                )
                """);
            if(context.getConnection().getMetaData().getDatabaseProductName().equalsIgnoreCase("PostgreSQL")) {
                for(String table:new String[]{"conversation_intents","calendar_notice_preferences"}) {
                    sql.execute("alter table "+table+" enable row level security");
                    sql.execute("alter table "+table+" force row level security");
                    for(String role:new String[]{"anon","authenticated"}) {
                        try(var check=context.getConnection().prepareStatement("select 1 from pg_roles where rolname=?")) {
                            check.setString(1,role);
                            try(var rows=check.executeQuery()) {
                                if(rows.next()) sql.execute("revoke all on table "+table+" from "+role);
                            }
                        }
                    }
                    sql.execute("create policy trusted_backend on "+table+" to current_user using (true) with check (true)");
                }
            }
        }
    }
}
