-- Event announcement emails: one mailing per send, with one row per recipient so sending can be paced (Gmail allows
-- about 500 emails a day), resumed after a restart, and followed in the admin (sent / waiting / failed).

create table event_mailing (
    id           uuid primary key default gen_random_uuid(),
    tenant_id    uuid not null references tenant(id),
    event_id     uuid not null references event(id) on delete cascade,
    subject      varchar(300) not null,
    message      text,                                   -- optional personal note above the event details
    audience     varchar(1000) not null,                 -- who it was sent to, in words (for the history list)
    status       varchar(20) not null,                   -- SENDING, DONE, CANCELLED
    base_url     varchar(255) not null,                  -- the site address for links and the flyer
    created_by   varchar(200) not null,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now()
);
create index event_mailing_event_idx on event_mailing (tenant_id, event_id, created_at desc);

create table event_mailing_recipient (
    id           uuid primary key default gen_random_uuid(),
    tenant_id    uuid not null references tenant(id),
    mailing_id   uuid not null references event_mailing(id) on delete cascade,
    contact_id   uuid references contact(id) on delete set null,
    email        varchar(254) not null,
    first_name   varchar(100),
    status       varchar(10) not null default 'PENDING', -- PENDING, SENT, FAILED, SKIPPED
    error        varchar(500),
    sent_at      timestamptz,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now()
);
create unique index event_mailing_recipient_once_idx on event_mailing_recipient (mailing_id, lower(email));
create index event_mailing_recipient_queue_idx on event_mailing_recipient (tenant_id, status, created_at);
create index event_mailing_recipient_sent_idx on event_mailing_recipient (tenant_id, sent_at);

do $$
declare t text;
begin
    foreach t in array array['event_mailing', 'event_mailing_recipient']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format($p$create policy tenant_isolation on %I
            using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
            with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
    end loop;
end $$;

grant select, insert, update, delete on event_mailing, event_mailing_recipient to ${appRole};
