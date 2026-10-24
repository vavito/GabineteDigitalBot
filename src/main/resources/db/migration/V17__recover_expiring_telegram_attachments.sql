alter table telegram_attachments add column deleting_at timestamp with time zone;

alter table telegram_attachments add constraint telegram_attachments_deleting_state_check
    check ((status = 'DELETING' and deleting_at is not null and storage_object_path is not null)
        or (status <> 'DELETING' and deleting_at is null));
