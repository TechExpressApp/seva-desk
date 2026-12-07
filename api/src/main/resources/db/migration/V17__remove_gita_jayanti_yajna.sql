-- The Gita Jayanti Yajna page and its sponsorship registrations were removed (2026-12-07). This undoes V16:
-- registrations made through that form go, the extra "details" column goes, and city, state and age are required again.

-- row-level security only shows rows of the temple that is set; the page belonged to ISKCON Somerset
select set_config('app.tenant_id', (select id::text from tenant where slug = 'iskconsomerset'), true);

-- registrations from the sponsorship form (live had none left; development databases may have test ones)
delete from event_registration where details ->> 'participation' is not null;
alter table event_registration drop column details;
alter table event_registration alter column city set not null;
alter table event_registration alter column state set not null;
alter table event_registration alter column age set not null;
revoke update on event_registration from ${appRole};

-- the page's fund, if no donation was ever recorded in it
delete from fund f
where f.name = 'Gita Jayanti' and f.tenant_id = (select id from tenant where slug = 'iskconsomerset')
  and not exists (select 1 from donation d where d.fund_id = f.id);
