-- Priest / Pujari services: the services the temple offers (e.g. Satyanarayan Puja) with a price and where they
-- are performed; the priests, which services each performs, their weekly hours and days off; and bookings that a
-- website visitor requests (no account needed), staff confirm (and may re-price), and the visitor then pays on
-- Stripe, which finalizes the booking.

create table priest_service (
    id                uuid primary key default gen_random_uuid(),
    tenant_id         uuid not null references tenant(id),
    name              varchar(120) not null,
    description       text,
    duration_minutes  int not null default 60 check (duration_minutes between 15 and 720),
    price             numeric(10,2) not null check (price >= 0),
    place             varchar(10) not null default 'EITHER' check (place in ('TEMPLE', 'HOME', 'EITHER')),
    active            boolean not null default true,
    sort_order        int not null default 0,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now()
);
create index priest_service_tenant_idx on priest_service (tenant_id);

create table priest (
    id                uuid primary key default gen_random_uuid(),
    tenant_id         uuid not null references tenant(id),
    name              varchar(120) not null,
    phone             varchar(30),
    email             varchar(254),
    languages         varchar(200),
    about             varchar(1000),
    active            boolean not null default true,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now()
);
create index priest_tenant_idx on priest (tenant_id);

-- The services a priest performs; a priest with none listed performs them all.
create table priest_skill (
    tenant_id   uuid not null references tenant(id),
    priest_id   uuid not null references priest(id) on delete cascade,
    service_id  uuid not null references priest_service(id) on delete cascade,
    primary key (priest_id, service_id)
);

-- Weekly hours: weekday 1 = Monday ... 7 = Sunday, in the temple's time zone.
create table priest_hours (
    id          uuid primary key default gen_random_uuid(),
    tenant_id   uuid not null references tenant(id),
    priest_id   uuid not null references priest(id) on delete cascade,
    weekday     smallint not null check (weekday between 1 and 7),
    starts      time not null,
    ends        time not null check (ends > starts)
);
create index priest_hours_priest_idx on priest_hours (priest_id);

create table priest_time_off (
    id          uuid primary key default gen_random_uuid(),
    tenant_id   uuid not null references tenant(id),
    priest_id   uuid not null references priest(id) on delete cascade,
    from_date   date not null,
    to_date     date not null check (to_date >= from_date),
    note        varchar(200)
);
create index priest_time_off_priest_idx on priest_time_off (priest_id, from_date);

create table priest_booking (
    id                uuid primary key default gen_random_uuid(),
    tenant_id         uuid not null references tenant(id),
    service_id        uuid not null references priest_service(id),
    priest_id         uuid references priest(id),
    contact_id        uuid references contact(id),
    service_name      varchar(120) not null,
    name              varchar(200) not null,
    email             varchar(254) not null,
    phone             varchar(30) not null,
    booking_date      date not null,
    starts            time not null,
    ends              time not null,
    place             varchar(10) not null check (place in ('TEMPLE', 'HOME')),
    address           varchar(500),
    gotra             varchar(100),
    nakshatra         varchar(100),
    note              varchar(1000),
    amount            numeric(10,2) not null check (amount >= 0),
    status            varchar(20) not null default 'REQUESTED'
                      check (status in ('REQUESTED', 'APPROVED', 'PAID', 'DECLINED', 'CANCELLED')),
    access_key        varchar(64) not null,      -- in the visitor's pay link (they have no account)
    staff_note        varchar(1000),
    checkout_session  varchar(100),
    payment_intent    varchar(100),
    paid_at           timestamptz,
    refunded          numeric(10,2) not null default 0,
    decided_by        varchar(254),
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now()
);
create index priest_booking_priest_date_idx on priest_booking (priest_id, booking_date);
create index priest_booking_tenant_date_idx on priest_booking (tenant_id, booking_date);

do $$
declare t text;
begin
    foreach t in array array['priest_service', 'priest', 'priest_skill', 'priest_hours', 'priest_time_off', 'priest_booking']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format($p$create policy tenant_isolation on %I
            using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
            with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
        execute format('grant select, insert, update, delete on %I to ${appRole}', t);
    end loop;
end $$;
