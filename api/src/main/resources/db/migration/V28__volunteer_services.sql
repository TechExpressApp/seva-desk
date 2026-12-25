-- Volunteer management: service slots (a service on one date, with a start and end time and how many devotees it
-- needs) and the devotees doing each one. Brahmana services need second initiation, Arati services first (or
-- second) initiation; Temple services are open to everyone, and devotees can sign up for them in the app.

alter table contact add column core_devotee boolean not null default false;  -- a label for regular, trusted volunteers

create table volunteer_service (
    id             uuid primary key default gen_random_uuid(),
    tenant_id      uuid not null references tenant(id),
    name           varchar(120) not null,
    qualification  varchar(20)  not null check (qualification in ('BRAHMANA', 'ARATI', 'TEMPLE')),
    service_date   date         not null,
    starts_at      time         not null,
    ends_at        time         not null check (ends_at > starts_at),
    needed         int          not null default 1 check (needed between 1 and 100),
    notes          varchar(500),
    series_id      uuid,                    -- services created together with "repeat" share this
    created_at     timestamptz  not null default now(),
    updated_at     timestamptz  not null default now()
);
create index volunteer_service_date_idx on volunteer_service (tenant_id, service_date);
create index volunteer_service_series_idx on volunteer_service (series_id);

create table volunteer_assignment (
    id           uuid primary key default gen_random_uuid(),
    tenant_id    uuid not null references tenant(id),
    service_id   uuid not null references volunteer_service(id) on delete cascade,
    contact_id   uuid not null references contact(id) on delete cascade,
    self_signup  boolean not null default false,  -- the devotee signed up in the app (Temple services)
    assigned_by  varchar(254),
    created_at   timestamptz not null default now(),
    unique (service_id, contact_id)
);
create index volunteer_assignment_contact_idx on volunteer_assignment (contact_id);

do $$
declare t text;
begin
    foreach t in array array['volunteer_service', 'volunteer_assignment']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format($p$create policy tenant_isolation on %I
            using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
            with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
    end loop;
end $$;

grant select, insert, update, delete on volunteer_service, volunteer_assignment to ${appRole};
