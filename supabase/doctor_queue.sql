-- ============================================================================
-- SmartCare: the doctor's real patient queue.
-- get_doctor_schedule(p_days) returns the logged-in doctor's own appointments from
-- today (Malaysia time) up to p_days ahead (0 to 14): patient name, time, booking
-- status, whether the patient has checked in, and whether the consultation is
-- already recorded. Doctors only; other users get an error. Read-only.
-- Run once in the Supabase SQL Editor. Safe to run again.
-- ============================================================================

create or replace function public.get_doctor_schedule(p_days integer default 7)
returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_doctor integer;
  v_today date := (now() at time zone 'Asia/Kuala_Lumpur')::date;
  v_days integer := least(greatest(coalesce(p_days, 7), 0), 14);
begin
  select d.doctor_id into v_doctor
  from doctor d join user_account u on u.user_id = d.user_id
  where u.user_id = public.current_user_id()
    and u.role = 'DOCTOR' and u.account_status = 'ACTIVE' and d.is_active;
  if v_doctor is null then
    raise exception '[SC] Only doctors can see a patient queue.' using hint = 'NOT_ALLOWED';
  end if;

  return coalesce((
    select jsonb_agg(jsonb_build_object(
             'appointment_id', a.appointment_id,
             'patient_name', p.full_name,
             'slot_start', s.slot_start,
             'booking_status', a.booking_status::text,
             'checked_in', exists (select 1 from attendance_record r
                                   where r.appointment_id = a.appointment_id
                                     and r.attendance_status::text = 'CHECKED_IN'),
             'recorded', exists (select 1 from medical_history h where h.appointment_id = a.appointment_id))
           order by s.slot_start, a.appointment_id)
    from appointment a
    join appointment_slot s on s.slot_id = a.slot_id
    join patient p on p.patient_id = a.patient_id
    where s.doctor_id = v_doctor
      and s.slot_start >= v_today
      and s.slot_start < v_today + v_days + 1
      and a.booking_status::text in ('BOOKED', 'CONFIRMED', 'COMPLETED')
  ), '[]'::jsonb);
end;
$$;

revoke execute on function public.get_doctor_schedule(integer) from public, anon;
grant execute on function public.get_doctor_schedule(integer) to authenticated;

-- Check: should say "function created" with no error.
select 'get_doctor_schedule ready' as result;
