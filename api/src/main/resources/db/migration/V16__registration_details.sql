-- Registrations from forms that ask for more than the basic fields (e.g. the Gita Jayanti Yajna: adults, children,
-- sponsored chapters, payment method and status). Those forms don't ask for city, state or age, so they are optional.
alter table event_registration add column details jsonb not null default '{}'::jsonb;
alter table event_registration alter column city drop not null;
alter table event_registration alter column state drop not null;
alter table event_registration alter column age drop not null;

-- a card payment arriving later marks the registration as paid
grant update on event_registration to ${appRole};
