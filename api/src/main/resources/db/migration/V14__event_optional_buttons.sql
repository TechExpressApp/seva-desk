-- Staff can hide the "Register" and/or "Sponsor or donate" buttons on an event's page and in its emails.
alter table event add column show_register boolean not null default true;
alter table event add column show_donate boolean not null default true;
