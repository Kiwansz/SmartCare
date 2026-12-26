-- ============================================================================
-- SmartCare: automatic no-show, 1 hour after the appointment starts.
-- Run in the Supabase SQL Editor, one step at a time. Safe to run again.
-- Undo: auto_no_show_rollback.sql
--
-- Why: a missed appointment stayed BOOKED until staff pressed "No-show". Until
-- then it counted towards the patient's maximum active appointments, so the
-- patient could not book again, and it was too late to cancel online.
--
-- What it does: every 5 minutes the database looks for appointments that are
-- still BOOKED or CONFIRMED, started at least 1 hour ago, and have NO check-in
-- record (not checked in, not waiting for a late check-in decision). Those
-- become NO_SHOW. So it happens 60 to 65 minutes after the start time.
--   - Staff do not need to press anything.
--   - The patient can book again straight away (NO_SHOW is not "active").
--   - Reports count it as a no-show, like one marked by staff.
--   - A late check-in (PENDING_VERIFICATION) is never touched; staff decide it.
--   - Each change is written to appointment_event_log, with no staff user.
-- Times are Malaysia time, like the slot times.
-- ============================================================================


-- ---------------------------------------------------------------- STEP 1
-- Preview only, changes nothing. Shows what the first run would change.
-- Old test bookings that were never closed are included: check the list.
select a.appointment_id, a.patient_id, a.booking_status, s.slot_start
from public.appointment a
join public.appointment_slot s on s.slot_id = a.slot_id
where a.booking_status::text in ('BOOKED', 'CONFIRMED')
  and s.slot_start + interval '60 minutes' <= (now() at time zone 'Asia/Kuala_Lumpur')
  and not exists (select 1 from public.clinic_attendance r where r.appointment_id = a.appointment_id)
order by s.slot_start;


-- ---------------------------------------------------------------- STEP 2
-- The function. Returns how many appointments it marked.
create or replace function public.auto_mark_no_show(p_after_minutes integer default 60)
returns integer
language plpgsql
set search_path = public
as $$
declare
  v_now   timestamp := now() at time zone 'Asia/Kuala_Lumpur';
  v_ids   integer[];
begin
  with missed as (
    update appointment a
       set booking_status = 'NO_SHOW'
      from appointment_slot s
     where s.slot_id = a.slot_id
       and a.booking_status::text in ('BOOKED', 'CONFIRMED')
       and s.slot_start + make_interval(mins => p_after_minutes) <= v_now
       and not exists (select 1 from clinic_attendance r where r.appointment_id = a.appointment_id)
    returning a.appointment_id
  )
  select coalesce(array_agg(appointment_id), '{}') into v_ids from missed;

  if cardinality(v_ids) = 0 then
    return 0;
  end if;

  -- The history line is a record only: if the log table refuses it, the
  -- no-shows above still stand.
  begin
    insert into appointment_event_log (appointment_id, event_type, old_value, new_value, actor_user_id, event_at)
    select id, 'NO_SHOW', null,
           'Marked no-show automatically: no check-in ' || p_after_minutes || ' minutes after the start time',
           null, v_now
      from unnest(v_ids) as id;
  exception when others then
    raise warning 'auto_mark_no_show: event log skipped (%)', sqlerrm;
  end;

  return cardinality(v_ids);
end;
$$;

-- Only the database's own scheduler may run it, not the app.
revoke execute on function public.auto_mark_no_show(integer) from public, anon, authenticated;


-- ---------------------------------------------------------------- STEP 3
-- Run it every 5 minutes. Needs the pg_cron extension: Database > Extensions >
-- pg_cron > Enable (or the first line below does it).
create extension if not exists pg_cron;

select cron.schedule(
  'smartcare-auto-no-show',
  '*/5 * * * *',
  $$select public.auto_mark_no_show(60)$$
);


-- ---------------------------------------------------------------- STEP 4
-- Check, a few minutes later: each run and how it went.
select j.jobname, d.status, d.return_message, d.start_time
from cron.job_run_details d
join cron.job j on j.jobid = d.jobid
where j.jobname = 'smartcare-auto-no-show'
order by d.start_time desc
limit 5;
