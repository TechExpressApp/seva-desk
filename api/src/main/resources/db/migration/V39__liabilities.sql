-- Dashboard: what the temple owes (a mortgage, a loan, ...), entered by an administrator like the fixed assets.
create table liability (
    id         uuid          primary key default gen_random_uuid(),
    tenant_id  uuid          not null references tenant(id),
    name       varchar(120)  not null,
    amount     numeric(14,2) not null check (amount >= 0),
    notes      varchar(500),
    created_at timestamptz   not null default now(),
    updated_at timestamptz   not null default now()
);
create index liability_tenant_idx on liability (tenant_id);

alter table liability enable row level security;
alter table liability force row level security;
create policy tenant_isolation on liability
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

grant select, insert, update, delete on liability to ${appRole};
