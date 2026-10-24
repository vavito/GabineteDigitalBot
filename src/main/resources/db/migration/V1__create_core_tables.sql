create table businesses (
    id uuid primary key,
    version bigint,
    name varchar(120) not null unique,
    financial_context varchar(20) not null
        check (financial_context in ('PERSONAL', 'OFFICE', 'BUSINESS'))
);

create table expenses (
    id uuid primary key,
    version bigint,
    business_id uuid not null references businesses(id),
    amount numeric(19,2) not null check (amount > 0),
    currency varchar(3) not null,
    occurred_on date not null,
    category varchar(80) not null,
    description varchar(500) not null,
    payer varchar(120) not null
);
create index expenses_business_date_idx on expenses(business_id, occurred_on);

create table tasks (
    id uuid primary key,
    version bigint,
    business_id uuid references businesses(id),
    description varchar(500) not null,
    priority varchar(10) not null check (priority in ('LOW','MEDIUM','HIGH')),
    status varchar(10) not null check (status in ('PENDING','COMPLETED')),
    due_at timestamp with time zone
);
create index tasks_status_due_idx on tasks(status, due_at);
