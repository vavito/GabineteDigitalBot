alter table businesses add column normalized_name varchar(240);
create index businesses_normalized_name_idx on businesses(normalized_name);

create table business_aliases (
    id uuid primary key,
    version bigint,
    business_id uuid not null references businesses(id),
    alias varchar(120) not null,
    normalized_alias varchar(240) not null,
    constraint business_alias_unique unique (business_id, normalized_alias)
);
create index business_alias_normalized_idx on business_aliases(normalized_alias);
