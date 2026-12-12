-- ============================================================================
-- SmartCare chatbot: PREFLIGHT 2. Read only, changes nothing.
-- The first preflight showed four "RAISE EXCEPTION" lines whose message continues on the
-- next lines (in book_appointment, cancel_appointment and reschedule_appointment).
-- This prints each of them with the 4 lines that follow, so the app can map every
-- error sentence to a friendly message. One cell: right-click, Copy cell, paste back.
-- ============================================================================
with lines as (
  select p.proname as fn, x.ord, x.l
  from pg_proc p
  join pg_namespace n on n.oid = p.pronamespace
  cross join lateral regexp_split_to_table(pg_get_functiondef(p.oid), E'\n') with ordinality as x(l, ord)
  where n.nspname = 'public'
    and p.proname in ('book_appointment', 'cancel_appointment', 'reschedule_appointment')
)
select jsonb_pretty(coalesce(jsonb_agg(jsonb_build_object(
         'fn', a.fn,
         'text', (select string_agg(trim(regexp_replace(b.l, '\r', '', 'g')), ' ' order by b.ord)
                  from lines b where b.fn = a.fn and b.ord between a.ord and a.ord + 4))
       order by a.fn, a.ord), '[]'::jsonb)) as multi_line_errors
from lines a
where trim(regexp_replace(a.l, '\r', '', 'g')) ~* '^raise exception\s*$';
