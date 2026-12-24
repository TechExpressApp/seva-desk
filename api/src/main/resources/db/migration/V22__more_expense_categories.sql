-- More expense categories: Maintenance & Repairs, Donations, Rent, Supplies, Taxes & Fees.

alter table expense drop constraint expense_category_check;
alter table expense add constraint expense_category_check check (category in
    ('MISC', 'FESTIVALS', 'FLOWERS', 'GUEST_EXPENSES', 'MAINTENANCE_REPAIRS', 'DONATIONS', 'RENT',
     'TEMPLE_CONSTRUCTION', 'PRASADAM', 'SUPPLIES', 'TAXES_FEES', 'UTILITIES'));
