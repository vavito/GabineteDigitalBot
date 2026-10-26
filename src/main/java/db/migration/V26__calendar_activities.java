package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V26__calendar_activities extends BaseJavaMigration {
    @Override public void migrate(Context context) throws Exception {
        try(var sql=context.getConnection().createStatement()) {
            sql.execute("alter table calendar_notice_preferences add column notifications_enabled boolean not null default true");
            sql.execute("""
                create table scheduled_activities (
                    id uuid primary key, source_request_id uuid not null, parameters_json text not null,
                    title varchar(200) not null, description varchar(1000), kind varchar(20) not null,
                    starts_at timestamp with time zone, ends_at timestamp with time zone, scheduled_date date,
                    time_zone varchar(100) not null, notify_enabled boolean not null, minutes_before integer,
                    calendar_id varchar(300) not null, calendar_event_id varchar(300) not null,
                    status varchar(20) not null check (status in ('PENDING','ACTIVE','CANCELLED','NEEDS_DATE')),
                    origin varchar(30) not null, origin_id varchar(300), sync_attempts integer not null default 0,
                    next_sync_at timestamp with time zone not null, last_sync_at timestamp with time zone,
                    last_error varchar(500), created_at timestamp with time zone not null, updated_at timestamp with time zone not null,
                    unique(calendar_id,calendar_event_id), unique(origin,origin_id),
                    check (kind in ('TASK','EVENT','REMINDER')),
                    check ((notify_enabled and minutes_before is not null and minutes_before between 0 and 10080) or (not notify_enabled and minutes_before is null)),
                    check (status='NEEDS_DATE' or (starts_at is not null and ends_at is not null and ends_at>starts_at and scheduled_date is null)
                        or (starts_at is null and ends_at is null and scheduled_date is not null))
                )
                """);
            sql.execute("create index scheduled_activities_sync_idx on scheduled_activities(status,next_sync_at)");
            if("PostgreSQL".equalsIgnoreCase(context.getConnection().getMetaData().getDatabaseProductName())) {
                sql.execute("alter table scheduled_activities enable row level security");
                sql.execute("alter table scheduled_activities force row level security");
                sql.execute("create policy trusted_backend on scheduled_activities to current_user using (true) with check (true)");
                for(String role:new String[]{"anon","authenticated"}) {
                    try(var check=context.getConnection().prepareStatement("select 1 from pg_roles where rolname=?")) {
                        check.setString(1,role);try(var rows=check.executeQuery()) {
                            if(rows.next()) sql.execute("revoke all on scheduled_activities from "+role);
                        }
                    }
                }
            }
        }
    }
}
