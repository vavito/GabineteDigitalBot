create table reminders (
    id uuid primary key,
    description varchar(500) not null,
    due_at_local timestamp without time zone not null,
    time_zone varchar(100) not null,
    due_at timestamp with time zone not null,
    status varchar(16) not null check (status in ('SCHEDULED', 'CANCELLED')),
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create index ix_reminders_status_due on reminders(status, due_at, id);

create table reminder_idempotency_guard (
    id integer primary key check (id = 1)
);
insert into reminder_idempotency_guard (id) values (1);
