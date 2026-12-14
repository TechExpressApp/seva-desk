-- Devotee accounts for the SevaDesk app. Anyone can sign up with email and password; a devotee is an app_user with
-- no staff roles. They must confirm their email (a one-time link, purpose VERIFY in password_token) before signing in.
-- Staff logins were created by an administrator with an invitation email, so they count as confirmed.
alter table app_user add column email_verified boolean not null default true;

-- a devotee deletes their own account (required by the app stores): their links go first
grant delete on password_token to ${appRole};
grant delete on app_user to ${appRole};
