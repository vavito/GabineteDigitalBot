create table telegram_attachment_captions (
    attachment_id uuid primary key references telegram_attachments(id) on delete cascade,
    caption varchar(1024) not null
);

insert into telegram_attachment_captions (attachment_id, caption)
select id, caption from telegram_attachments where caption is not null and caption <> '';

alter table telegram_attachments drop column caption;
