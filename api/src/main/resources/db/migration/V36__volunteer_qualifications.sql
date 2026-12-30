-- Volunteer service qualifications renamed, and Core Devotee added:
-- Brahmana -> Second Initiation, Arati -> First Initiation, Temple -> Anyone.
alter table volunteer_service drop constraint if exists volunteer_service_qualification_check;
update volunteer_service set qualification = case qualification
    when 'BRAHMANA' then 'SECOND_INITIATION'
    when 'ARATI' then 'FIRST_INITIATION'
    when 'TEMPLE' then 'ANYONE'
    else qualification end;
alter table volunteer_service add constraint volunteer_service_qualification_check
    check (qualification in ('SECOND_INITIATION', 'FIRST_INITIATION', 'CORE_DEVOTEE', 'ANYONE'));
