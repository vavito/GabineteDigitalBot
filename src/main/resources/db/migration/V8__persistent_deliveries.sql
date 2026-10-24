create table deliveries (
    id uuid primary key,
    idempotency_key varchar(200) not null unique,
    channel varchar(40) not null,
    recipient varchar(180) not null,
    content text not null,
    status varchar(16) not null check (status in ('PENDING', 'SENDING', 'SENT', 'FAILED', 'UNKNOWN')),
    available_at timestamp with time zone not null,
    attempt_count integer not null default 0 check (attempt_count >= 0),
    max_attempts integer not null check (max_attempts > 0),
    locked_until timestamp with time zone,
    claim_token uuid,
    provider_message_id varchar(200),
    last_error varchar(2000),
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null,
    constraint ck_deliveries_claim_state check (
        (status = 'SENDING' and locked_until is not null and claim_token is not null)
        or
        (status <> 'SENDING' and locked_until is null and claim_token is null)
    ),
    constraint ck_deliveries_attempt_limit check (attempt_count <= max_attempts)
);

create index ix_deliveries_ready on deliveries(status, available_at, created_at);
create index ix_deliveries_expired on deliveries(status, locked_until);

create table delivery_idempotency_guard (
    id integer primary key check (id = 1)
);
insert into delivery_idempotency_guard (id) values (1);
