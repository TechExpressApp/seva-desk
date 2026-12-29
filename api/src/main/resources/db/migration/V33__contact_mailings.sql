-- Emails to groups of contacts from the Contacts page (not tied to an event): their own subject and text, an
-- optional flyer image and an optional button. They use the same queue, pacing and unsubscribe as event emails.
create table mail_flyer (
    id            uuid primary key default gen_random_uuid(),
    tenant_id     uuid not null references tenant(id),
    content_type  varchar(50) not null,
    data          bytea not null,
    created_at    timestamptz not null default now()
);
alter table mail_flyer enable row level security;
alter table mail_flyer force row level security;
create policy tenant_isolation on mail_flyer
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
grant select, insert on mail_flyer to ${appRole};

alter table event_mailing alter column event_id drop not null;
alter table event_mailing add column flyer_id uuid references mail_flyer(id);
alter table event_mailing add column button_label varchar(60);
alter table event_mailing add column button_url varchar(500);
create index event_mailing_general_idx on event_mailing (tenant_id, created_at desc) where event_id is null;
