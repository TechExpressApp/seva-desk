-- Expenses get a required category alongside the purpose, from a fixed list.

alter table expense add column category varchar(30);

-- Existing expenses: construction stays construction, everything else starts as Misc (editable on the screen).
update expense set category = case when purpose = 'CONSTRUCTION' then 'TEMPLE_CONSTRUCTION' else 'MISC' end;

alter table expense
    alter column category set not null,
    add constraint expense_category_check check (category in
        ('UTILITIES', 'PRASADAM', 'FESTIVALS', 'FLOWERS', 'GUEST_EXPENSES', 'TEMPLE_CONSTRUCTION', 'MISC'));
