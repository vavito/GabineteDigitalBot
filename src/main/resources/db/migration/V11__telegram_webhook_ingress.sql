create table telegram_update_idempotency_guard (
    id integer primary key check (id = 1)
);
insert into telegram_update_idempotency_guard (id) values (1);

create table telegram_update_receipts (
    update_id bigint primary key check (update_id > 0),
    user_id bigint not null check (user_id > 0),
    chat_id bigint not null,
    message_id bigint not null check (message_id > 0),
    payload_hash varchar(64) not null,
    job_id uuid not null unique references background_jobs(id),
    received_at timestamp with time zone not null
);
