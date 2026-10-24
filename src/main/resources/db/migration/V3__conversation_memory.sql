create table conversations (
    id uuid primary key,
    version bigint,
    created_at timestamp with time zone not null,
    next_turn bigint not null,
    active_request_id uuid
);

alter table assistant_requests add column conversation_id uuid;
alter table assistant_requests add column turn_index bigint;

-- Legacy requests keep their result and become independent conversations.
-- The user text was not stored before V3, so no transcript is invented.
insert into conversations(id, version, created_at, next_turn, active_request_id)
select id, 0, created_at, 1, case when status = 'RUNNING' then id else null end
from assistant_requests;
update assistant_requests set conversation_id = id, turn_index = 1;
alter table assistant_requests alter column conversation_id set not null;
alter table assistant_requests alter column turn_index set not null;
alter table assistant_requests add constraint assistant_request_conversation_fk
    foreign key (conversation_id) references conversations(id);
alter table assistant_requests add constraint assistant_request_turn_unique
    unique (conversation_id, turn_index);

create table conversation_messages (
    id uuid primary key,
    conversation_id uuid not null references conversations(id),
    request_id uuid not null references assistant_requests(id),
    turn_index bigint not null,
    role varchar(10) not null check (role in ('user', 'assistant')),
    content text not null,
    tool_context text,
    created_at timestamp with time zone not null,
    constraint conversation_message_turn_unique unique (conversation_id, turn_index, role),
    constraint conversation_message_request_unique unique (request_id, role)
);
create index conversation_history_idx on conversation_messages(conversation_id, turn_index);
