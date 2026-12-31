-- Monthly sadhana reports from the website's /sadhana form, one per devotee per month (sending it again replaces it).
-- "Shelter" (aspiring for initiation) joins the devotee statuses.
alter table contact drop constraint if exists contact_devotee_status_check;
alter table contact add constraint contact_devotee_status_check
    check (devotee_status in ('VISITOR', 'PRACTICING', 'SHELTER', 'FIRST_INITIATED', 'SECOND_INITIATED'));

create table sadhana_report (
    id                     uuid primary key default gen_random_uuid(),
    tenant_id              uuid not null references tenant(id),
    contact_id             uuid references contact(id) on delete set null,
    report_month           date not null check (extract(day from report_month) = 1),   -- the month's first day
    -- as typed on the form: a family sharing one email address shares a contact, but each person has their own report
    first_name             varchar(100) not null,
    last_name              varchar(100) not null,
    person_key             varchar(201) not null,       -- the full name in lower case
    initiated_name         varchar(100),
    devotee_status         varchar(20)  not null
        check (devotee_status in ('PRACTICING', 'SHELTER', 'FIRST_INITIATED', 'SECOND_INITIATED')),
    email                  varchar(254) not null,
    phone                  varchar(30)  not null,
    rounds                 int          not null check (rounds in (1, 2, 4, 8, 16)),
    makes_up_rounds        boolean      not null,
    follows_principles     boolean      not null,
    principles_difficulty  varchar(2000),
    offers_bhoga           boolean      not null,
    bhoga_difficulty       varchar(2000),
    reads_daily            boolean      not null,
    reading_difficulty     varchar(2000),
    feels_bliss            boolean      not null,
    assistance             varchar(2000),
    created_at             timestamptz  not null default now(),
    updated_at             timestamptz  not null default now(),
    unique (tenant_id, contact_id, report_month, person_key)
);
create index sadhana_report_month_idx on sadhana_report (tenant_id, report_month);
create index sadhana_report_contact_idx on sadhana_report (contact_id);

alter table sadhana_report enable row level security;
alter table sadhana_report force row level security;
create policy tenant_isolation on sadhana_report
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

grant select, insert, update, delete on sadhana_report to ${appRole};
