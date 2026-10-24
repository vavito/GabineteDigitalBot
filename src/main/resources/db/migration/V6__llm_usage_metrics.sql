create table llm_usage_budget_state (
    id integer primary key check (id = 1),
    period_start date not null,
    spent_usd numeric(18,10) not null default 0 check (spent_usd >= 0),
    reserved_usd numeric(18,10) not null default 0 check (reserved_usd >= 0)
);

insert into llm_usage_budget_state (id, period_start, spent_usd, reserved_usd)
values (1, date '1970-01-01', 0, 0);

create table llm_call_metrics (
    id uuid primary key,
    request_id uuid not null references assistant_requests(id),
    call_index integer not null check (call_index >= 0),
    period_start date not null,
    provider varchar(40) not null,
    model varchar(120) not null,
    effort varchar(12) not null,
    status varchar(20) not null check (status in ('STARTED','COMPLETED','FAILED')),
    started_at timestamp with time zone not null,
    finished_at timestamp with time zone,
    duration_ms bigint check (duration_ms >= 0),
    input_tokens bigint check (input_tokens >= 0),
    output_tokens bigint check (output_tokens >= 0),
    reasoning_tokens bigint check (reasoning_tokens >= 0),
    reserved_cost_usd numeric(18,10) not null check (reserved_cost_usd >= 0),
    estimated_cost_usd numeric(18,10) check (estimated_cost_usd >= 0),
    constraint uq_llm_call_request_index unique (request_id, call_index)
);

create index ix_llm_call_metrics_period_started on llm_call_metrics(period_start, started_at desc);
