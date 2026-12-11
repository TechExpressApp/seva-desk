-- Ask Prabhuji visitors become contacts (source "Ask Prabhuji"). Each visitor is linked to the contact with the same
-- email or phone, or to a new one. Email/WhatsApp consent is given only by ticking "Keep me updated" when signing in.
alter table chat_visitor add column contact_id uuid references contact(id) on delete set null;

-- Visitors who signed in before this change: link them by email, then by phone (last 10 digits) ...
update chat_visitor v set contact_id = (
    select c.id from contact c
    where c.tenant_id = v.tenant_id
      and ((v.email is not null and lower(c.email) = v.email)
        or (v.whatsapp is not null
            and right(regexp_replace(coalesce(c.phone, ''), '[^0-9]', '', 'g'), 10) = right(regexp_replace(v.whatsapp, '[^0-9]', '', 'g'), 10)))
    order by (v.email is not null and lower(c.email) = v.email) desc, c.created_at
    limit 1)
where v.contact_id is null;

-- ... or give them a new contact, without consent (they were never asked)
insert into contact (tenant_id, first_name, last_name, email, phone, custom_fields, consent_email, consent_whatsapp)
select v.tenant_id,
       split_part(v.full_name, ' ', 1),
       nullif(substr(v.full_name, length(split_part(v.full_name, ' ', 1)) + 2), ''),
       v.email, v.whatsapp,
       jsonb_build_object('source', 'Ask Prabhuji', 'chatVisitor', v.id::text),
       false, false
from chat_visitor v
where v.contact_id is null;

update chat_visitor v set contact_id = c.id
from contact c
where v.contact_id is null and c.tenant_id = v.tenant_id and c.custom_fields ->> 'chatVisitor' = v.id::text;

update contact set custom_fields = custom_fields - 'chatVisitor' where custom_fields ? 'chatVisitor';
