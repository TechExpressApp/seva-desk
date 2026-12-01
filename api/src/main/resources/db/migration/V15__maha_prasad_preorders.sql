-- Maha Prasad pre-orders: products are either shop items (books, devotional items) or Maha Prasad snacks.
-- An order with Maha Prasad is picked up at the temple on a set Sunday, stored in pickup_date.
alter table shop_product add column category varchar(20) not null default 'GIFT'
    check (category in ('GIFT', 'PRASAD'));
alter table shop_order add column pickup_date date;
create index shop_order_pickup_idx on shop_order (tenant_id, pickup_date) where pickup_date is not null;
