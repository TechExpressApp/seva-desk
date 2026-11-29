-- Gift shop: products (with photos), percent-off coupons, orders paid through the temple's Stripe account,
-- and one-time sign-in links so customers can see their orders.

create table shop_product (
    id            uuid primary key default gen_random_uuid(),
    tenant_id     uuid not null references tenant(id),
    name          varchar(200) not null,
    description   text,
    price         numeric(10,2) not null check (price >= 0),
    shipping_cost numeric(10,2) not null default 0 check (shipping_cost >= 0),   -- per item, ship-to-home only
    stock_qty     integer not null default 0 check (stock_qty >= 0),
    active        boolean not null default true,                                 -- shown in the shop
    sort_order    integer not null default 0,
    image_version integer not null default 0,                                    -- 0 = no photo; bumps on upload
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now()
);
create index shop_product_tenant_idx on shop_product (tenant_id, active, sort_order, name);

-- Photos live in the database so they are included in the backups.
create table shop_product_image (
    product_id    uuid primary key references shop_product(id) on delete cascade,
    tenant_id     uuid not null references tenant(id),
    content_type  varchar(50) not null,
    data          bytea not null,
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now()
);

create table shop_coupon (
    id            uuid primary key default gen_random_uuid(),
    tenant_id     uuid not null references tenant(id),
    code          varchar(40) not null,
    percent_off   integer not null check (percent_off between 1 and 100),
    active        boolean not null default true,
    expires_on    date,                                  -- last day it can be used (temple's time zone)
    max_uses      integer check (max_uses > 0),          -- null = unlimited
    times_used    integer not null default 0,
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now()
);
create unique index shop_coupon_code_idx on shop_coupon (tenant_id, upper(code));

create sequence shop_order_number_seq start 1001;

create table shop_order (
    id                uuid primary key default gen_random_uuid(),
    tenant_id         uuid not null references tenant(id),
    order_number      varchar(20) not null unique,
    access_key        varchar(64) not null,              -- private link to the thank-you page right after paying
    status            varchar(30) not null,
    customer_name     varchar(200) not null,
    customer_email    varchar(254) not null,
    customer_phone    varchar(40)  not null,
    contact_id        uuid references contact(id),
    delivery          varchar(10) not null check (delivery in ('PICKUP', 'SHIP')),
    ship_line1        varchar(200),
    ship_line2        varchar(200),
    ship_city         varchar(100),
    ship_state        varchar(100),
    ship_zip          varchar(20),
    coupon_code       varchar(40),
    coupon_percent    integer,
    subtotal          numeric(10,2) not null,
    discount          numeric(10,2) not null default 0,
    shipping          numeric(10,2) not null default 0,
    total             numeric(10,2) not null,
    stripe_session_id varchar(255) unique,
    payment_reference varchar(255),
    paid_at           timestamptz,
    stock_restored    boolean not null default false,    -- set when a paid order is cancelled and items go back
    tracking_number   varchar(100),
    staff_note        varchar(1000),
    base_url          varchar(255) not null,             -- the address the order was placed on, for email links
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now()
);
create index shop_order_tenant_status_idx on shop_order (tenant_id, status, created_at desc);
create index shop_order_tenant_email_idx on shop_order (tenant_id, lower(customer_email), created_at desc);

create table shop_order_item (
    id            uuid primary key default gen_random_uuid(),
    tenant_id     uuid not null references tenant(id),
    order_id      uuid not null references shop_order(id) on delete cascade,
    product_id    uuid references shop_product(id) on delete set null,
    product_name  varchar(200) not null,
    unit_price    numeric(10,2) not null,
    unit_shipping numeric(10,2) not null,
    quantity      integer not null check (quantity > 0),
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now()
);
create index shop_order_item_order_idx on shop_order_item (order_id);

-- One-time "sign in to see your orders" links. Only the SHA-256 hash of the token is stored.
create table shop_login_token (
    id          uuid primary key default gen_random_uuid(),
    tenant_id   uuid not null references tenant(id),
    email       varchar(254) not null,
    token_hash  varchar(64) not null unique,
    expires_at  timestamptz not null,
    used_at     timestamptz,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now()
);
create index shop_login_token_email_idx on shop_login_token (tenant_id, lower(email), created_at desc);

do $$
declare t text;
begin
    foreach t in array array['shop_product', 'shop_product_image', 'shop_coupon', 'shop_order', 'shop_order_item',
                             'shop_login_token']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format($p$create policy tenant_isolation on %I
            using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
            with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
    end loop;
end $$;

grant select, insert, update, delete on shop_product, shop_product_image, shop_coupon, shop_order_item to ${appRole};
grant select, insert, update on shop_order, shop_login_token to ${appRole};
grant usage on sequence shop_order_number_seq to ${appRole};

-- Switch the shop on for every temple (it only appears on a temple's website once it has active products
-- and a "Gift Shop" menu link).
update tenant set enabled_modules = enabled_modules || '["shop"]'::jsonb
 where not enabled_modules ? 'shop';
