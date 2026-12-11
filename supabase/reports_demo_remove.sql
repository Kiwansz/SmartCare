-- ============================================================================
-- SmartCare Reports module: REMOVE all DEMO data made by reports_demo_seed.sql.
-- Deletes exactly the rows listed in public.reports_demo_rows (and rows other
-- screens may have added to those demo appointments), then drops that list.
-- Real data is never touched. Safe to run more than once.
-- ============================================================================
do $$
declare
  v_appts integer[];
  t text;
begin
  if to_regclass('public.reports_demo_rows') is null then
    raise notice 'No demo data found.';
    return;
  end if;
  select coalesce(array_agg(id), '{}') into v_appts from reports_demo_rows where tbl = 'appointment';

  delete from chat_message where message_id in (select id from reports_demo_rows where tbl = 'chat_message');
  delete from chat_session where session_id in (select id from reports_demo_rows where tbl = 'chat_session');

  -- Anything attached to a demo appointment, also rows added later by other screens.
  foreach t in array array['feedback', 'medical_certificate', 'medical_history', 'follow_up',
                           'attendance_record', 'reminder', 'appointment_event_log'] loop
    if to_regclass('public.' || t) is not null then
      execute format('delete from public.%I where appointment_id = any ($1)', t) using v_appts;
    end if;
  end loop;

  delete from appointment where appointment_id = any (v_appts);
  delete from appointment_slot where slot_id in (select id from reports_demo_rows where tbl = 'appointment_slot');
  delete from patient where patient_id in (select id from reports_demo_rows where tbl = 'patient');
  delete from doctor where doctor_id in (select id from reports_demo_rows where tbl = 'doctor');
  delete from user_account where user_id in (select id from reports_demo_rows where tbl = 'user_account');

  drop table public.reports_demo_rows;
  raise notice 'DEMO data removed.';
end $$;
