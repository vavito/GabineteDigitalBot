create table summary_runs (
    id uuid primary key,
    summary_date date not null unique,
    time_zone varchar(100) not null,
    job_id uuid not null unique references background_jobs(id),
    status varchar(16) not null check (status in ('QUEUED', 'PROCESSING', 'COMPLETED', 'FAILED')),
    snapshot_json text,
    last_error varchar(2000),
    completed_at timestamp with time zone,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null,
    constraint ck_summary_runs_completion check (
        (status = 'COMPLETED' and snapshot_json is not null and completed_at is not null)
        or (status <> 'COMPLETED' and completed_at is null)
    )
);

create index ix_summary_runs_status_date on summary_runs(status, summary_date);

create table summary_run_idempotency_guard (
    id integer primary key check (id = 1)
);
insert into summary_run_idempotency_guard (id) values (1);
