-- ISKCON Somerset: Vivek Arora already holds life membership card IS/2026/1022. Set before the other members are
-- numbered (when the app starts), so they get 1000 onwards and the next new member continues from 1023.
update life_member m set member_id = 'IS/2026/1022'
  from contact c
 where c.id = m.contact_id and c.tenant_id = m.tenant_id
   and m.tenant_id = (select id from tenant where slug = 'iskconsomerset')
   and lower(trim(c.first_name)) = 'vivek' and lower(trim(c.last_name)) = 'arora'
   and m.member_id is null;
