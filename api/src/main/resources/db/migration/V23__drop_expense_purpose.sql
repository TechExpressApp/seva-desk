-- Expenses are described by their category only: the purpose is removed.

alter table expense drop constraint expense_purpose_check;
alter table expense drop column purpose;
