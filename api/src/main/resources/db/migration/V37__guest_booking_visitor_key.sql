-- Guest house requests from the public website (no account): the secret in the visitor's links to their booking page,
-- where they see its status and pay once staff approve. Null for requests made in the app by signed-in devotees.
alter table guest_booking add column access_key varchar(64);
comment on column guest_booking.email is 'the guest''s email: their sign-in email in the app, or the one given on the website';
