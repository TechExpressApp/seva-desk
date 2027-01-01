-- Look and feel an administrator chooses in the app (Admin -> Website settings): colours, fonts, corners, text size.
-- It wins over primary_color, accent_color and soft_color, which stay as the temple's original colours.
alter table tenant add column look jsonb;

-- The app may change this column only; the rest of a temple's row is still read-only to it.
grant update (look) on tenant to ${appRole};
