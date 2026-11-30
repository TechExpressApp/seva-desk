-- Event flyers uploaded in the admin. Stored in the database so they are included in the backups.

alter table event add column flyer_version integer not null default 0;   -- 0 = no flyer; bumps on every upload

create table event_flyer (
    event_id      uuid primary key references event(id) on delete cascade,
    tenant_id     uuid not null references tenant(id),
    content_type  varchar(50) not null,
    data          bytea not null,
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now()
);

alter table event_flyer enable row level security;
alter table event_flyer force row level security;
create policy tenant_isolation on event_flyer
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

grant select, insert, update, delete on event_flyer to ${appRole};
