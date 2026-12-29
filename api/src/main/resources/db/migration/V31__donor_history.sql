-- Giving from earlier years: totals loaded from before SevaDesk (IMPORT) and totals of archived years (ARCHIVE).
-- They count in a donor's "Total given" alongside the donations still in SevaDesk.
create table donor_year_total (
    id          uuid primary key default gen_random_uuid(),
    tenant_id   uuid not null references tenant(id),
    contact_id  uuid not null references contact(id),
    year        integer not null check (year between 1900 and 2200),
    amount      numeric(12,2) not null check (amount >= 0),
    gifts       integer check (gifts >= 0),                  -- unknown for some imported totals
    source      varchar(10) not null check (source in ('IMPORT', 'ARCHIVE')),
    created_at  timestamptz not null default now(),
    created_by  varchar(200),
    unique (tenant_id, contact_id, year, source)
);
create index donor_year_total_contact_idx on donor_year_total (tenant_id, contact_id);

-- One row per archived year: what was archived, and the CSV file that keeps the donations' details.
create table donation_archive (
    id              uuid primary key default gen_random_uuid(),
    tenant_id       uuid not null references tenant(id),
    year            integer not null,
    donations       integer not null,                       -- recorded donations
    voided          integer not null,
    total           numeric(14,2) not null,                 -- recorded donations, all donors
    donors          integer not null,
    anonymous_total numeric(14,2) not null,
    file_name       varchar(200) not null,
    archived_at     timestamptz not null default now(),
    archived_by     varchar(200),
    unique (tenant_id, year)
);

do $$
declare t text;
begin
  foreach t in array array['donor_year_total','donation_archive'] loop
    execute format('alter table %I enable row level security', t);
    execute format('alter table %I force row level security', t);
    execute format($p$create policy tenant_isolation on %I
        using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
        with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
  end loop;
end $$;

grant select, insert, update, delete on donor_year_total to ${appRole};
grant select, insert on donation_archive to ${appRole};
-- archiving a year removes its donations (their details are kept in the archive CSV)
grant delete on donation to ${appRole};
