create table approval_idempotency_guard (
    id integer primary key check (id = 1)
);
insert into approval_idempotency_guard (id) values (1);

create table pending_actions (
    id uuid primary key,
    source_request_id uuid not null references assistant_requests(id),
    user_id bigint not null check (user_id > 0),
    action_name varchar(100) not null,
    parameters_json text not null,
    parameters_sha256 varchar(64) not null check (length(parameters_sha256) = 64),
    status varchar(16) not null check (status in ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'EXECUTED', 'CANCELLED')),
    created_at timestamp with time zone not null,
    expires_at timestamp with time zone not null,
    resolved_at timestamp with time zone,
    constraint ck_pending_actions_expiry check (expires_at > created_at),
    constraint ck_pending_actions_resolution check (
        (status = 'PENDING' and resolved_at is null)
        or (status <> 'PENDING' and resolved_at is not null)
    )
);

create index ix_pending_actions_user_status_expiry on pending_actions(user_id, status, expires_at);
