-- ============================================================================
-- SmartCare Reports module: PREFLIGHT (read only, changes nothing).
-- Run in the Supabase SQL Editor and send back the result as CSV or a
-- screenshot. One result grid with three columns: section, item, detail.
-- No patient names, IC numbers or comment text are returned.
-- ============================================================================
with
cols as (
  select 'column' as section,
         c.table_name || '.' || c.column_name as item,
         c.data_type || coalesce('(' || c.character_maximum_length || ')', '')
           || case when c.is_nullable = 'NO' then ' not null' else '' end
           || coalesce(' default ' || c.column_default, '') as detail,
         c.table_name as t, c.ordinal_position as o
  from information_schema.columns c
  where c.table_schema = 'public'
    and c.table_name in ('feedback','medical_history','medical_certificate','appointment',
      'appointment_slot','attendance_record','follow_up','chat_message','chat_session',
      'doctor','patient','clinic_setting','user_account','appointment_event_log','staff')
),
checks as (
  select 'check' as section, rel.relname || '.' || con.conname as item,
         pg_get_constraintdef(con.oid) as detail
  from pg_constraint con join pg_class rel on rel.oid = con.conrelid
  join pg_namespace n on n.oid = rel.relnamespace
  where n.nspname = 'public' and con.contype in ('c','u','f')
    and rel.relname in ('feedback','medical_history','medical_certificate','appointment',
      'appointment_slot','follow_up','chat_message','doctor','patient','attendance_record')
),
rls as (
  select 'rls' as section, c.relname as item,
         case when c.relrowsecurity then 'ON' else 'off' end
           || ', policies: ' || coalesce((select string_agg(p.policyname || ' (' || p.cmd || ' to ' || array_to_string(p.roles, ',') || ')', '; ')
                                          from pg_policies p where p.schemaname = 'public' and p.tablename = c.relname), 'none') as detail
  from pg_class c join pg_namespace n on n.oid = c.relnamespace
  where n.nspname = 'public' and c.relkind = 'r'
),
grants as (
  select 'table_grant' as section, table_name || ' -> ' || grantee as item,
         string_agg(privilege_type, ',' order by privilege_type) as detail
  from information_schema.role_table_grants
  where table_schema = 'public' and grantee in ('anon','authenticated')
    and table_name in ('feedback','medical_history','patient','appointment','chat_message')
  group by table_name, grantee
),
funcs as (
  select 'function' as section,
         p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')' as item,
         case when p.proname in ('submit_feedback','complete_visit','book_appointment',
                                 'cancel_appointment','reschedule_appointment','staff_book_appointment',
                                 'issue_medical_certificate','mark_no_show','log_chat_message')
              then pg_get_functiondef(p.oid)
              else 'exists, security definer=' || p.prosecdef end as detail
  from pg_proc p join pg_namespace n on n.oid = p.pronamespace
  where n.nspname = 'public'
),
vals as (
  select 'values' as section, 'appointment.booking_status=' || coalesce(booking_status::text,'null') as item, count(*)::text as detail
  from appointment group by booking_status
  union all
  select 'values', 'appointment_slot.slot_status=' || coalesce(slot_status::text,'null'), count(*)::text
  from appointment_slot group by slot_status
  union all
  select 'values', 'patient.gender=' || coalesce(gender::text,'null'), count(*)::text from patient group by gender
  union all
  select 'values', 'doctor.specialization=' || coalesce(specialization::text,'null') || ' active=' || coalesce(is_active::text,'null'), count(*)::text
  from doctor group by specialization, is_active
  union all
  select 'values', 'follow_up rows', count(*)::text from follow_up
  union all
  select 'values', 'feedback rows', count(*)::text from feedback
  union all
  select 'values', 'medical_history rows', count(*)::text from medical_history
  union all
  select 'values', 'medical_certificate rows', count(*)::text from medical_certificate
  union all
  select 'values', 'chat_message rows', count(*)::text from chat_message
),
-- Time zone check: compare stored defaults with the server clock.
tz as (
  select 'timezone' as section, 'server now()' as item, now()::text as detail
  union all select 'timezone', 'show timezone', current_setting('TimeZone')
  union all select 'timezone', 'KL now', (now() at time zone 'Asia/Kuala_Lumpur')::text
  union all select 'timezone', 'latest appointment_slot.slot_start', max(slot_start)::text from appointment_slot
)
select section, item, detail from (
  select section, item, detail, 1 as g, t as k, o from cols
  union all select section, item, detail, 2, item, 0 from checks
  union all select section, item, detail, 3, item, 0 from rls
  union all select section, item, detail, 4, item, 0 from grants
  union all select section, item, detail, 5, item, 0 from funcs
  union all select section, item, detail, 6, item, 0 from vals
  union all select section, item, detail, 7, item, 0 from tz
) x
order by g, k, o;

-- ----------------------------------------------------------------------------
-- Second query (run separately): the newest 5 timestamps with default now(),
-- to see whether they are UTC. Compare with the time you know they were made.
-- ----------------------------------------------------------------------------
-- select 'appointment.booked_at' as col, booked_at::text from appointment order by booked_at desc nulls last limit 5;
