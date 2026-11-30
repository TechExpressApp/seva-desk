-- New contacts are "OK to email" and "OK to WhatsApp" unless staff untick it.
alter table contact alter column consent_email set default true;
alter table contact alter column consent_whatsapp set default true;

-- Existing contacts get Yes too, except anyone who used the unsubscribe link in an event email
-- (they were emailed, so they had said yes, and are now No).
update contact set consent_whatsapp = true where not consent_whatsapp;
update contact c set consent_email = true
 where not c.consent_email
   and not exists (select 1 from event_mailing_recipient r where r.contact_id = c.id);
