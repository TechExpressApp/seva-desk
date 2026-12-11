-- "Ask Prabhuji", the website's question box. Visitors give their name and an email or WhatsApp number before asking;
-- each may ask a limited number of questions a day, and the temple's daily spend on answers is capped.

create table chat_visitor (
    id           uuid primary key default gen_random_uuid(),
    tenant_id    uuid not null references tenant(id),
    full_name    varchar(100) not null,
    email        varchar(200),                           -- lower case
    whatsapp     varchar(20),                            -- digits, with a leading + when given
    created_at   timestamptz not null default now(),
    last_seen_at timestamptz not null default now(),
    check (email is not null or whatsapp is not null)
);
create unique index chat_visitor_email_idx on chat_visitor (tenant_id, email) where email is not null;
create unique index chat_visitor_whatsapp_idx on chat_visitor (tenant_id, whatsapp) where whatsapp is not null;

-- questions and spend per visitor per day (the temple's own calendar day); the day's total is the sum
create table chat_usage (
    tenant_id    uuid not null references tenant(id),
    visitor_id   uuid not null references chat_visitor(id) on delete cascade,
    day          date not null,
    questions    integer not null default 0,
    cost_micros  bigint not null default 0,              -- US dollars × 1,000,000
    primary key (visitor_id, day)
);
create index chat_usage_day_idx on chat_usage (tenant_id, day);

do $$
declare t text;
begin
    foreach t in array array['chat_visitor', 'chat_usage']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format($p$create policy tenant_isolation on %I
            using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
            with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
    end loop;
end $$;

grant select, insert, update, delete on chat_visitor, chat_usage to ${appRole};
