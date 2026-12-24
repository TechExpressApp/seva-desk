-- The Supplies expense category is replaced by Gift Shop; Supplies expenses move to Gift Shop.

alter table expense drop constraint expense_category_check;
update expense set category = 'GIFT_SHOP' where category = 'SUPPLIES';
alter table expense add constraint expense_category_check check (category in
    ('MISC', 'FESTIVALS', 'FLOWERS', 'GUEST_EXPENSES', 'MAINTENANCE_REPAIRS', 'DONATIONS', 'RENT',
     'TEMPLE_CONSTRUCTION', 'PRASADAM', 'GIFT_SHOP', 'TAXES_FEES', 'UTILITIES'));
