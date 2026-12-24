-- Dashboard: the carry forward balance an administrator enters for each year, and the temple's fixed assets.

create table year_balance (
    tenant_id     uuid          not null references tenant(id),
    fiscal_year   varchar(10)   not null,             -- as on receipts: "2026", or "2026-27" for an April start
    carry_forward numeric(14,2) not null,
    updated_at    timestamptz   not null default now(),
    primary key (tenant_id, fiscal_year)
);

create table fixed_asset (
    id         uuid          primary key default gen_random_uuid(),
    tenant_id  uuid          not null references tenant(id),
    name       varchar(120)  not null,
    value      numeric(14,2) not null check (value >= 0),
    notes      varchar(500),
    created_at timestamptz   not null default now(),
    updated_at timestamptz   not null default now()
);
create index fixed_asset_tenant_idx on fixed_asset (tenant_id);

do $$
declare t text;
begin
    foreach t in array array['year_balance', 'fixed_asset']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format($p$create policy tenant_isolation on %I
            using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
            with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
    end loop;
end $$;

grant select, insert, update, delete on year_balance, fixed_asset to ${appRole};
