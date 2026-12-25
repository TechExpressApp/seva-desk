-- Birthday wishes: one row per greeting sent, so a person is greeted once on their birthday even if the server
-- restarts or the same email address is on more than one contact.

create table birthday_greeting (
    id             uuid primary key default gen_random_uuid(),
    tenant_id      uuid not null references tenant(id),
    contact_id     uuid not null references contact(id) on delete cascade,
    person         varchar(100) not null,     -- who has the birthday: the devotee, their spouse or a child
    email          varchar(254) not null,     -- where it was sent (lower case)
    greeting_date  date not null,
    sent_at        timestamptz not null default now(),
    unique (tenant_id, email, person, greeting_date)
);

alter table birthday_greeting enable row level security;
alter table birthday_greeting force row level security;
create policy tenant_isolation on birthday_greeting
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- update: merging duplicate contacts moves these to the contact that is kept
grant select, insert, update, delete on birthday_greeting to ${appRole};
