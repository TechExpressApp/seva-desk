-- Year-end donation letters (Donors page): what the letter says and who signs it, and which donors were emailed theirs.

create table tax_letter_settings (
    tenant_id        uuid primary key references tenant(id),
    legal_name       varchar(200),
    ein              varchar(20),
    address          varchar(300),
    signer_name      varchar(120),
    signer_title     varchar(120),
    signature        bytea,                 -- the signer's signature: a PNG or JPEG image
    signature_type   varchar(20),           -- image/png or image/jpeg
    intro            text,                  -- the opening paragraph
    tax_status       text,                  -- e.g. "... is a tax-exempt organization. Our EIN is ..."
    goods_statement  text,                  -- e.g. "No goods or services were provided in exchange ..."
    updated_at       timestamptz not null default now()
);

create table tax_letter_email (
    id          uuid primary key default gen_random_uuid(),
    tenant_id   uuid not null references tenant(id),
    contact_id  uuid not null references contact(id) on delete cascade,
    tax_year    int not null,
    email       varchar(254) not null,
    sent_at     timestamptz not null default now(),
    sent_by     varchar(254)
);
create index tax_letter_email_year_idx on tax_letter_email (tenant_id, tax_year, contact_id);

do $$
declare t text;
begin
    foreach t in array array['tax_letter_settings', 'tax_letter_email']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('alter table %I force row level security', t);
        execute format($p$create policy tenant_isolation on %I
            using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
            with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
    end loop;
end $$;

grant select, insert, update on tax_letter_settings to ${appRole};
-- update: merging duplicate contacts moves the record of sent letters to the contact that is kept
grant select, insert, update on tax_letter_email to ${appRole};
