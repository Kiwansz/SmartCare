-- ============================================================================
-- SmartCare: REMOVE the visit history made by patient_history_seed.sql.
-- Deletes exactly the rows listed in public.patient_history_rows, plus rows other
-- screens later added to those appointments (ratings, prescriptions, records...).
-- The 10 patient accounts themselves are kept. Safe to run more than once.
-- ============================================================================
do $$
declare
  v_appts integer[];
  t text;
begin
  if to_regclass('public.patient_history_rows') is null then
    raise notice 'No history found.';
    return;
  end if;
  select coalesce(array_agg(id), '{}') into v_appts from patient_history_rows where tbl = 'appointment';

  -- Prescription items hang off prescriptions, not appointments.
  if to_regclass('public.prescription_item') is not null and to_regclass('public.prescription') is not null
     and exists (select 1 from information_schema.columns
                  where table_schema = 'public' and table_name = 'prescription' and column_name = 'appointment_id') then
    execute 'delete from public.prescription_item where prescription_id in
               (select prescription_id from public.prescription where appointment_id = any ($1))' using v_appts;
  end if;

  -- Anything attached to these appointments, also rows added later by other screens.
  foreach t in array array['feedback', 'medical_certificate', 'medical_history', 'follow_up', 'prescription',
                           'medical_document', 'attendance_record', 'reminder', 'appointment_event_log'] loop
    if exists (select 1 from information_schema.columns
                where table_schema = 'public' and table_name = t and column_name = 'appointment_id') then
      execute format('delete from public.%I where appointment_id = any ($1)', t) using v_appts;
    end if;
  end loop;

  delete from appointment where appointment_id = any (v_appts);
  delete from appointment_slot where slot_id in (select id from patient_history_rows where tbl = 'appointment_slot');

  drop table public.patient_history_rows;
  raise notice 'History removed. The 10 patient accounts are kept.';
end $$;
