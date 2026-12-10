-- ============================================================================
-- SmartCare Reports module: PREFLIGHT 2 (read only, changes nothing).
-- Run in the Supabase SQL Editor and export the result as CSV.
-- Needed before the RLS stage: the exact rules of the existing feedback
-- policies, what clinic_feedback / clinic_attendance are, and which tables
-- with RLS off are open to the anon key.
-- ============================================================================
select 'policy' as section, tablename || '.' || policyname as item,
       cmd || ' to ' || array_to_string(roles, ',') || ' using: ' || coalesce(qual, '-')
         || ' check: ' || coalesce(with_check, '-') as detail
from pg_policies
where schemaname = 'public' and tablename in ('feedback', 'medical_history', 'chat_message', 'chat_session')
union all
select 'relation', c.relname,
       case c.relkind when 'v' then 'VIEW: ' || pg_get_viewdef(c.oid, true)
                      when 'r' then 'TABLE' else c.relkind::text end
from pg_class c join pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relname like 'clinic\_%' escape '\'
union all
select 'function', p.proname, pg_get_functiondef(p.oid)
from pg_proc p join pg_namespace n on n.oid = p.pronamespace
where n.nspname = 'public' and p.proname in ('clinic_now', 'clinic_require_clinic', 'is_clinic_staff', 'sc_is_clinic_staff')
union all
select 'open_to_anon', t.table_name, string_agg(t.privilege_type, ',' order by t.privilege_type)
from information_schema.role_table_grants t
join pg_class c on c.relname = t.table_name
join pg_namespace n on n.oid = c.relnamespace and n.nspname = 'public'
where t.table_schema = 'public' and t.grantee = 'anon' and not c.relrowsecurity and c.relkind = 'r'
group by t.table_name
union all
select 'schema', nspname, 'exists' from pg_namespace where nspname in ('mc_private', 'extensions')
order by 1, 2;
