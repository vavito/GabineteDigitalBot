create table assistant_requests (
    id uuid primary key,
    version bigint,
    message_hash varchar(64) not null,
    status varchar(20) not null check (status in ('RUNNING','COMPLETED','FAILED','LIMITED')),
    created_at timestamp with time zone not null,
    result_json text
);
