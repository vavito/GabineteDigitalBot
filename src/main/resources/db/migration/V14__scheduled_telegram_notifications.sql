alter table deliveries add column expires_at timestamp with time zone;

create table telegram_scheduled_notifications (
    id uuid primary key,
    source_type varchar(10) not null check (source_type in ('REMINDER', 'SUMMARY')),
    source_id uuid not null,
    recipient varchar(180) not null,
    status varchar(10) not null check (status in ('QUEUED', 'SKIPPED', 'FAILED')),
    due_at timestamp with time zone not null,
    expires_at timestamp with time zone not null,
    delivery_id uuid unique references deliveries(id),
    skip_reason varchar(500),
    created_at timestamp with time zone not null,
    unique (source_type, source_id),
    check (expires_at > due_at),
    check ((status = 'QUEUED' and delivery_id is not null and skip_reason is null)
        or (status in ('SKIPPED', 'FAILED') and delivery_id is null and skip_reason is not null))
);
