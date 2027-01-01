-- Website settings an administrator changes in the app (Admin -> Website settings). They win over tenant.site, which is
-- written by the temple's settings file on each release.
create table website_settings (
    tenant_id     uuid primary key references tenant(id),
    calendar_url  varchar(1000),          -- this year's temple calendar; blank: the one in tenant.site
    updated_at    timestamptz not null default now()
);

alter table website_settings enable row level security;
alter table website_settings force row level security;
create policy tenant_isolation on website_settings
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

grant select, insert, update on website_settings to ${appRole};
