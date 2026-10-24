create table background_jobs (
    id uuid primary key,
    job_type varchar(80) not null,
    payload text not null,
    status varchar(16) not null check (status in ('QUEUED', 'PROCESSING', 'COMPLETED', 'FAILED')),
    available_at timestamp with time zone not null,
    attempt_count integer not null default 0 check (attempt_count >= 0),
    max_attempts integer not null check (max_attempts > 0),
    locked_until timestamp with time zone,
    claimed_by varchar(120),
    claim_token uuid,
    last_error varchar(2000),
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null,
    constraint ck_background_jobs_claim_state check (
        (status = 'PROCESSING' and locked_until is not null and claimed_by is not null and claim_token is not null)
        or
        (status <> 'PROCESSING' and locked_until is null and claimed_by is null and claim_token is null)
    )
);

create index ix_background_jobs_ready on background_jobs(status, available_at, created_at);
create index ix_background_jobs_expired on background_jobs(status, locked_until);
