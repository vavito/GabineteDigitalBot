create table finance_spreadsheet_user_tabs (
    spreadsheet_id varchar(255) not null,
    sheet_id integer not null,
    title varchar(100) not null,
    created_at timestamptz not null,
    updated_at timestamptz not null,
    primary key (spreadsheet_id, sheet_id)
);

create table finance_spreadsheet_sync_operations (
    operation_id uuid primary key,
    spreadsheet_id varchar(255) not null,
    expense_id uuid not null references expenses(id),
    category_key varchar(200) not null,
    payload_sha256 varchar(64) not null check (length(payload_sha256) = 64),
    status varchar(24) not null check (status in
        ('PENDING', 'APPLYING', 'VERIFIED', 'APPLIED_UNVERIFIED', 'UNKNOWN', 'CONFLICT')),
    tab_name varchar(100),
    claim_token uuid,
    locked_until timestamptz,
    attempt_count integer not null default 0 check (attempt_count >= 0),
    last_error varchar(2000),
    created_at timestamptz not null,
    updated_at timestamptz not null,
    unique (spreadsheet_id, expense_id),
    constraint ck_finance_sheet_sync_claim check (
        (status = 'APPLYING' and claim_token is not null and locked_until is not null)
        or (status <> 'APPLYING' and claim_token is null and locked_until is null)
    )
);

create table finance_spreadsheet_sync_leases (
    resource_key varchar(600) primary key,
    claim_token uuid not null,
    locked_until timestamptz not null
);

create table finance_spreadsheet_edit_operations (
    action_id uuid primary key references pending_actions(id),
    precondition_json text not null,
    precondition_sha256 varchar(64) not null check (length(precondition_sha256) = 64),
    status varchar(24) not null check (status in ('PENDING', 'APPLYING', 'VERIFIED', 'UNKNOWN', 'CONFLICT')),
    locked_until timestamptz,
    last_error varchar(2000),
    created_at timestamptz not null,
    updated_at timestamptz not null,
    constraint ck_finance_sheet_edit_lease check (
        (status = 'APPLYING' and locked_until is not null)
        or (status <> 'APPLYING' and locked_until is null)
    )
);

create index ix_finance_sheet_sync_expense_status
    on finance_spreadsheet_sync_operations(expense_id, status);
