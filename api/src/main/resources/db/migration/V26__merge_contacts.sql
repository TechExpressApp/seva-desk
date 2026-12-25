-- Merging duplicate contacts moves their event registrations to the contact that is kept. Registrations otherwise
-- stay as they were made, so the app may change only which contact a registration belongs to.
grant update (contact_id) on event_registration to ${appRole};
