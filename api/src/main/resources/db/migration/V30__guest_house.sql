-- Guest house: rooms with a description and a price per night; bookings that a signed-in devotee requests, an
-- administrator approves, and the devotee then pays for on Stripe; and the general check-in instructions.

create table guest_room (
    id               uuid primary key default gen_random_uuid(),
    tenant_id        uuid not null references tenant(id),
    name             varchar(120) not null,
    description      text,
    price_per_night  numeric(10,2) not null check (price_per_night >= 0),
    max_guests       int not null default 2 check (max_guests between 1 and 50),
    instructions     text,                       -- this room's part of the check-in email (e.g. floor, key code)
    active           boolean not null default true,
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now()
);
create index guest_room_tenant_idx on guest_room (tenant_id);

create table guesthouse_settings (
    tenant_id        uuid primary key references tenant(id),
    instructions     text,                       -- for every guest: address, parking, rules
    check_in_time    time not null default '15:00',
    check_out_time   time not null default '11:00',
    updated_at       timestamptz not null default now()
);

create table guest_booking (
    id                uuid primary key default gen_random_uuid(),
    tenant_id         uuid not null references tenant(id),
    room_id           uuid not null references guest_room(id),
    contact_id        uuid not null references contact(id),
    email             varchar(254) not null,     -- the devotee's sign-in email
    guest_name        varchar(200) not null,
    phone             varchar(30),
    guests            int not null check (guests between 1 and 50),
    check_in          date not null,
    check_out         date not null check (check_out > check_in),
    amount            numeric(10,2) not null check (amount >= 0),
    status            varchar(20) not null default 'REQUESTED'
                      check (status in ('REQUESTED', 'APPROVED', 'CONFIRMED', 'REJECTED', 'CANCELLED')),
    guest_note        varchar(1000),
    staff_note        varchar(1000),             -- reason given when rejecting or cancelling
    checkout_session  varchar(100),
    payment_intent    varchar(100),
    paid_at           timestamptz,
    refunded          numeric(10,2) not null default 0,
    reminder_sent_at  timestamptz,
    decided_by        varchar(254),
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now()
);
create index guest_booking_room_dates_idx on guest_booking (room_id, check_in, check_out);
create index guest_booking_contact_idx on guest_booking (contact_id);

do $$
declare t text;
begin
    foreach t in array array['guest_room', 'guesthouse_settings', 'guest_booking']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format($p$create policy tenant_isolation on %I
            using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
            with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
    end loop;
end $$;

grant select, insert, update, delete on guest_room to ${appRole};
grant select, insert, update on guesthouse_settings, guest_booking to ${appRole};
