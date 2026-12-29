-- Life member IDs, e.g. IS/2026/1000: a prefix, the year they became a member, and a running number (from 1000)
-- that carries on across years. Given automatically; administrators can correct one (for an existing card).
alter table life_member add column member_id varchar(30);
create unique index life_member_member_id on life_member (tenant_id, member_id) where member_id is not null;
