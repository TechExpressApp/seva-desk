-- ISKCON life members: donors whose total giving (donations plus earlier-year totals) reached the temple's limit
-- ($3,333), or added by hand. Membership stays once given; staff may remove it (kept as REMOVED so it isn't re-added).
create table life_member (
    id            uuid primary key default gen_random_uuid(),
    tenant_id     uuid not null references tenant(id),
    contact_id    uuid not null references contact(id),
    member_since  date not null,
    source        varchar(10) not null check (source in ('AUTO', 'MANUAL')),
    status        varchar(10) not null default 'ACTIVE' check (status in ('ACTIVE', 'REMOVED')),
    welcome       varchar(10) not null default 'PENDING' check (welcome in ('PENDING', 'SENT', 'NOT_SENT')),
    welcomed_at   timestamptz,
    note          varchar(500),
    added_by      varchar(200),
    removed_by    varchar(200),
    removed_at    timestamptz,
    created_at    timestamptz not null default now(),
    unique (tenant_id, contact_id)
);

alter table life_member enable row level security;
alter table life_member force row level security;
create policy tenant_isolation on life_member
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

grant select, insert, update, delete on life_member to ${appRole};
