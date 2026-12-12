-- ============================================================================
-- SmartCare chatbot: PREFLIGHT. Read only, changes nothing.
-- Run in the Supabase SQL Editor. The result is ONE cell: right-click it, Copy cell,
-- and paste it back to Claude.
--
-- It lists, for chat_session, chat_message, faq, clinic_setting and doctor:
-- columns, constraints, RLS, policies, grants and triggers; the chat and appointment
-- functions with their settings and who may run them; every line of book_appointment,
-- cancel_appointment and reschedule_appointment that raises an error (for the
-- error-message mapping in the app); the clinic settings; row counts and existing FAQ rows.
-- No patient data is read.
-- ============================================================================
with
tbl as (
  select unnest(array['chat_session', 'chat_message', 'faq', 'clinic_setting', 'doctor']) as t
),
cols as (
  select c.table_name,
         jsonb_agg(jsonb_build_object('col', c.column_name, 'type', c.data_type,
                   'len', c.character_maximum_length, 'null', c.is_nullable,
                   'default', c.column_default) order by c.ordinal_position) as j
  from information_schema.columns c
  join tbl on tbl.t = c.table_name
  where c.table_schema = 'public'
  group by c.table_name
),
cons as (
  select cl.relname as table_name,
         jsonb_agg(jsonb_build_object('name', co.conname, 'def', pg_get_constraintdef(co.oid))
                   order by co.conname) as j
  from pg_constraint co
  join pg_class cl on cl.oid = co.conrelid
  join pg_namespace n on n.oid = cl.relnamespace
  join tbl on tbl.t = cl.relname
  where n.nspname = 'public'
  group by cl.relname
),
rls as (
  select cl.relname as table_name,
         jsonb_build_object('rls_on', cl.relrowsecurity, 'forced', cl.relforcerowsecurity) as j
  from pg_class cl
  join pg_namespace n on n.oid = cl.relnamespace
  join tbl on tbl.t = cl.relname
  where n.nspname = 'public' and cl.relkind = 'r'
),
pol as (
  select p.tablename as table_name,
         jsonb_agg(jsonb_build_object('name', p.policyname, 'cmd', p.cmd, 'roles', p.roles,
                   'using', p.qual, 'check', p.with_check) order by p.policyname) as j
  from pg_policies p
  join tbl on tbl.t = p.tablename
  where p.schemaname = 'public'
  group by p.tablename
),
grants as (
  select g.table_name,
         jsonb_agg(g.grantee || ':' || g.privilege_type order by g.grantee, g.privilege_type) as j
  from information_schema.role_table_grants g
  join tbl on tbl.t = g.table_name
  where g.table_schema = 'public' and g.grantee in ('anon', 'authenticated')
  group by g.table_name
),
trg as (
  select cl.relname as table_name, jsonb_agg(tg.tgname order by tg.tgname) as j
  from pg_trigger tg
  join pg_class cl on cl.oid = tg.tgrelid
  join pg_namespace n on n.oid = cl.relnamespace
  join tbl on tbl.t = cl.relname
  where n.nspname = 'public' and not tg.tgisinternal
  group by cl.relname
),
fns as (
  select jsonb_agg(jsonb_build_object(
           'name', p.proname,
           'args', pg_get_function_identity_arguments(p.oid),
           'returns', pg_get_function_result(p.oid),
           'security_definer', p.prosecdef,
           'config', p.proconfig,
           'anon_can_run', has_function_privilege('anon', p.oid, 'execute'),
           'authenticated_can_run', has_function_privilege('authenticated', p.oid, 'execute'))
         order by p.proname) as j
  from pg_proc p
  join pg_namespace n on n.oid = p.pronamespace
  where n.nspname = 'public'
    and p.proname in ('start_chat_session', 'log_chat_message', 'current_user_id', 'current_role_name',
                      'book_appointment', 'cancel_appointment', 'reschedule_appointment',
                      'get_reschedule_slots', 'get_slot_booked_counts', 'is_clinic_staff')
),
raises as (
  select jsonb_agg(jsonb_build_object('fn', p.proname, 'line', trim(x.l)) order by p.proname, x.ord) as j
  from pg_proc p
  join pg_namespace n on n.oid = p.pronamespace
  cross join lateral regexp_split_to_table(pg_get_functiondef(p.oid), E'\n') with ordinality as x(l, ord)
  where n.nspname = 'public'
    and p.proname in ('book_appointment', 'cancel_appointment', 'reschedule_appointment')
    and x.l ~* '(raise|\[SC\]|errcode|message)'
),
settings as (
  select jsonb_agg(to_jsonb(s)) as j from public.clinic_setting s
),
counts as (
  select jsonb_build_object(
    'faq', (select count(*) from public.faq),
    'chat_session', (select count(*) from public.chat_session),
    'chat_message', (select count(*) from public.chat_message),
    'chat_message_demo', (select count(*) from public.chat_message where message_text in ('DEMO message', 'DEMO reply')),
    'doctor_active', (select count(*) from public.doctor where is_active)
  ) as j
),
faqs as (
  select jsonb_agg(to_jsonb(f)) as j from public.faq f
)
select jsonb_pretty(jsonb_build_object(
  'now_clinic_time', (now() at time zone 'Asia/Kuala_Lumpur'),
  'columns', (select jsonb_object_agg(table_name, j) from cols),
  'constraints', (select jsonb_object_agg(table_name, j) from cons),
  'rls', (select jsonb_object_agg(table_name, j) from rls),
  'policies', (select coalesce(jsonb_object_agg(table_name, j), '{}'::jsonb) from pol),
  'grants', (select coalesce(jsonb_object_agg(table_name, j), '{}'::jsonb) from grants),
  'triggers', (select coalesce(jsonb_object_agg(table_name, j), '{}'::jsonb) from trg),
  'functions', (select j from fns),
  'error_lines', (select j from raises),
  'clinic_setting', (select j from settings),
  'counts', (select j from counts),
  'faq_rows', (select j from faqs)
)) as chatbot_preflight;
