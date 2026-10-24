create table telegram_attachments (
    id uuid primary key,
    update_id bigint not null unique references telegram_update_receipts(update_id),
    job_id uuid not null unique references background_jobs(id),
    user_id bigint not null check (user_id > 0),
    chat_id bigint not null,
    message_id bigint not null check (message_id > 0),
    kind varchar(12) not null check (kind in ('PHOTO', 'DOCUMENT', 'AUDIO', 'VOICE')),
    file_id varchar(512),
    original_file_name varchar(255),
    declared_mime_type varchar(200),
    declared_size_bytes bigint check (declared_size_bytes is null or declared_size_bytes >= 0),
    duration_seconds integer check (duration_seconds is null or duration_seconds >= 0),
    caption varchar(1024),
    status varchar(12) not null check (status in ('QUEUED', 'PROCESSING', 'STORED', 'DELETING', 'FAILED', 'EXPIRED')),
    storage_object_path varchar(512) unique,
    detected_mime_type varchar(200),
    stored_size_bytes bigint check (stored_size_bytes is null or stored_size_bytes >= 0),
    content_sha256 varchar(64),
    received_at timestamp with time zone not null,
    stored_at timestamp with time zone,
    expires_at timestamp with time zone not null,
    delete_retry_at timestamp with time zone,
    last_error varchar(500),
    check ((status = 'STORED' and storage_object_path is not null and stored_at is not null
            and file_id is null and detected_mime_type is not null and content_sha256 is not null)
        or (status <> 'STORED')),
    check ((status in ('QUEUED', 'PROCESSING') and file_id is not null)
        or (status not in ('QUEUED', 'PROCESSING'))),
    check ((status = 'DELETING' and storage_object_path is not null) or status <> 'DELETING')
);

create index telegram_attachments_expiration_idx
    on telegram_attachments (expires_at, id) where status = 'STORED';
