-- ============================================================================
-- SmartCare: read-only checks for the appointment tables and functions.
-- Changes NOTHING (select only). Returns ONE cell, "report", with every check:
--   1. columns of appointment, appointment_slot, appointment_event_log
--   2. the walk-in function's column names compared with the real columns
--   3. appointment functions with their arguments, and their source code
--   4. constraints and indexes on appointment_slot and appointment
--   5. Row Level Security and policies on the appointment tables
-- Run it, click the report cell, press Ctrl+C, and paste it to Claude.
-- ============================================================================

with
cols as (
  select string_agg(format('  %s.%s  %s  %s', table_name, column_name, udt_name,
                           case when is_nullable = 'NO' then 'not null' else 'null' end),
                    e'\n' order by table_name, ordinal_position) as txt
  from information_schema.columns
  where table_schema = 'public'
    and table_name in ('appointment', 'appointment_slot', 'appointment_event_log')
),
enums as (
  select string_agg(format('  %s: %s', t.typname, labels), e'\n' order by t.typname) as txt
  from (
    select t.oid, t.typname, string_agg(e.enumlabel, ', ' order by e.enumsortorder) as labels
    from pg_type t join pg_enum e on e.enumtypid = t.oid
    join pg_namespace n on n.oid = t.typnamespace
    where n.nspname = 'public'
    group by t.oid, t.typname
  ) t
),
-- Columns that staff_book_appointment (appointment_extras.sql) reads or writes.
walkin as (
  select string_agg(format('  %s.%s  %s', w.tbl, w.col,
                           case when c.column_name is null then 'MISSING' else 'ok' end),
                    e'\n' order by w.tbl, w.col) as txt
  from (values
    ('appointment', 'appointment_id'), ('appointment', 'patient_id'), ('appointment', 'slot_id'),
    ('appointment', 'booking_status'), ('appointment', 'visit_reason'), ('appointment', 'checkin_code'),
    ('appointment_slot', 'slot_id'), ('appointment_slot', 'slot_status'), ('appointment_slot', 'capacity'),
    ('clinic_setting', 'setting_id'), ('clinic_setting', 'max_active_appointments'),
    ('patient', 'patient_id')
  ) w(tbl, col)
  left join information_schema.columns c
    on c.table_schema = 'public' and c.table_name = w.tbl and c.column_name = w.col
),
funcs as (
  select string_agg(format('  %s(%s) returns %s%s', p.proname, pg_get_function_arguments(p.oid),
                           pg_get_function_result(p.oid),
                           case when p.prosecdef then '  [security definer]' else '' end),
                    e'\n' order by p.proname) as txt
  from pg_proc p join pg_namespace n on n.oid = p.pronamespace
  where n.nspname = 'public'
    and p.proname in ('is_clinic_staff', 'get_slot_booked_counts', 'close_appointment_slot',
                      'staff_book_appointment', 'book_appointment', 'cancel_appointment',
                      'reschedule_appointment', 'create_appointment_slot')
),
src as (
  select string_agg(format(e'----- %s -----\n%s', p.proname, pg_get_functiondef(p.oid)),
                    e'\n' order by p.proname) as txt
  from pg_proc p join pg_namespace n on n.oid = p.pronamespace
  where n.nspname = 'public'
    and p.proname in ('book_appointment', 'cancel_appointment', 'reschedule_appointment')
),
cons as (
  select string_agg(format('  %s  %s  %s', conrelid::regclass, conname, pg_get_constraintdef(oid)),
                    e'\n' order by conrelid::regclass::text, conname) as txt
  from pg_constraint
  where conrelid in ('public.appointment_slot'::regclass, 'public.appointment'::regclass)
),
idx as (
  select string_agg(format('  %s', indexdef), e'\n' order by tablename, indexname) as txt
  from pg_indexes
  where schemaname = 'public' and tablename in ('appointment_slot', 'appointment')
),
rls as (
  select string_agg(format('  %s  rls_on=%s forced=%s', c.relname, c.relrowsecurity, c.relforcerowsecurity),
                    e'\n' order by c.relname) as txt
  from pg_class c join pg_namespace n on n.oid = c.relnamespace
  where n.nspname = 'public'
    and c.relname in ('appointment', 'appointment_slot', 'appointment_event_log', 'doctor')
),
pol as (
  select string_agg(format('  %s  %s  %s  %s  using: %s  check: %s', tablename, policyname, roles, cmd,
                           coalesce(qual, '-'), coalesce(with_check, '-')),
                    e'\n' order by tablename, policyname) as txt
  from pg_policies
  where schemaname = 'public'
    and tablename in ('appointment', 'appointment_slot', 'appointment_event_log', 'doctor')
)
select concat_ws(e'\n\n',
  e'== 1. COLUMNS\n' || coalesce((select txt from cols), '  none'),
  e'== 1b. ENUM VALUES\n' || coalesce((select txt from enums), '  none'),
  e'== 2. WALK-IN FUNCTION COLUMNS\n' || coalesce((select txt from walkin), '  none'),
  e'== 3. FUNCTIONS\n' || coalesce((select txt from funcs), '  none'),
  e'== 4. CONSTRAINTS\n' || coalesce((select txt from cons), '  none'),
  e'== 4b. INDEXES\n' || coalesce((select txt from idx), '  none'),
  e'== 5. RLS\n' || coalesce((select txt from rls), '  none'),
  e'== 5b. POLICIES\n' || coalesce((select txt from pol), '  none'),
  e'== 6. SOURCE OF BOOK / CANCEL / RESCHEDULE\n' || coalesce((select txt from src), '  none')
) as report;
