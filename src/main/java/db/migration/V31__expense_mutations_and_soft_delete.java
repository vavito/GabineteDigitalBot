package db.migration;

import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Durable approval audit, logical deletion, and transactionally queued sheet reconciliation. */
public class V31__expense_mutations_and_soft_delete extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 2026111302; }

    @Override public void migrate(Context context) throws Exception {
        var connection=context.getConnection();
        try(var statement=connection.createStatement()) {
            statement.execute("alter table expenses add column deleted_at timestamptz");
            statement.execute("alter table expenses add column deleted_by_action_id uuid references pending_actions(id)");
            statement.execute("create index expenses_active_created_cursor_idx on expenses(created_at desc nulls last,id desc) where deleted_at is null");
            statement.execute("create index expenses_active_business_date_idx on expenses(business_id,occurred_on desc,id desc) where deleted_at is null");
            statement.execute("""
                create table expense_mutation_operations (
                    action_id uuid primary key references pending_actions(id),
                    expense_id uuid not null references expenses(id),
                    user_id bigint not null check(user_id > 0),
                    operation_kind varchar(12) not null check(operation_kind in ('UPDATE','DELETE')),
                    expected_version bigint not null,
                    payload_json text not null,
                    spreadsheet_id varchar(255),
                    sync_status varchar(16) not null check(sync_status in ('NOT_REQUIRED','PENDING','APPLYING','SYNCED','CONFLICT')),
                    available_at timestamptz not null,
                    claim_token uuid,
                    locked_until timestamptz,
                    attempt_count integer not null default 0 check(attempt_count >= 0),
                    last_error varchar(2000),
                    created_at timestamptz not null,
                    updated_at timestamptz not null,
                    check((sync_status='APPLYING' and claim_token is not null and locked_until is not null)
                       or (sync_status<>'APPLYING' and claim_token is null and locked_until is null))
                )
                """);
            statement.execute("create index expense_mutation_outbox_ready_idx on expense_mutation_operations(sync_status,available_at,created_at)");
            statement.execute("create index expense_mutation_expense_idx on expense_mutation_operations(expense_id,created_at desc)");
        }
        if(!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName()))return;
        String role;
        try(var statement=connection.createStatement();var rows=statement.executeQuery("select current_user")){rows.next();role=rows.getString(1);}
        try(var statement=connection.createStatement()) {
            statement.execute("alter table public.expense_mutation_operations enable row level security");
            statement.execute("alter table public.expense_mutation_operations force row level security");
            statement.execute("create policy gabinete_bot_backend_access on public.expense_mutation_operations for all to \""+role.replace("\"","\"\"")+"\" using(true) with check(true)");
            for(String untrusted:List.of("anon","authenticated")) {
                boolean exists;
                try(var query=connection.prepareStatement("select exists(select 1 from pg_roles where rolname=?)")) {
                    query.setString(1,untrusted);try(var rows=query.executeQuery()){rows.next();exists=rows.getBoolean(1);}
                }
                if(exists)statement.execute("revoke all privileges on table public.expense_mutation_operations from \""+untrusted+"\"");
            }
        }
    }
}
