-- ============================================================================
-- SmartCare: appointment fixes found by verify_appointment_schema.sql.
-- Run once in the Supabase SQL Editor. Safe to run again.
-- Undo: appointment_fix_rollback.sql
--
-- 1. staff_book_appointment (walk-in booking) now matches the real tables and
--    book_appointment: sets booking_channel = 'WALK_IN' and booked_at, reads the
--    active clinic_setting row (not setting_id = 1), refuses past slots, marks a
--    slot FULL when it fills up, writes the event log, and makes a check-in code
--    that is checked for uniqueness.
-- 2. Slot times: slot_start was unique on its own, so two doctors could not have
--    a slot at the same time. Now unique per doctor (doctor_id, slot_start).
-- 3. get_reschedule_slots(p_appointment_id): read-only, for the new Reschedule
--    screen. The patient's own active appointment, the reschedule cut-off, and
--    every slot in the next 14 days that is OPEN or FULL, with spots left.
--    (Patients cannot read FULL slots directly, so the screen needs this to
--    show "Full".) Shows no other patient's details.
-- ============================================================================

-- ---------------------------------------------------------------- 1
create or replace function public.staff_book_appointment(
  p_patient_id integer,
  p_slot_id integer,
  p_visit_reason text default ''
)
returns json
language plpgsql security definer set search_path = public as $$
declare
  v_now    timestamp := now() at time zone 'Asia/Kuala_Lumpur';
  v_slot   appointment_slot%rowtype;
  v_booked integer;
  v_active integer;
  v_max    integer;
  v_code   text;
  v_id     integer;
begin
  if not public.is_clinic_staff() then
    raise exception '[SC] Only clinic staff can book for a patient.';
  end if;
  if not exists (select 1 from patient where patient_id = p_patient_id) then
    raise exception '[SC] Patient not found.';
  end if;
  if p_visit_reason is not null and char_length(trim(p_visit_reason)) > 255 then
    raise exception '[SC] Visit reason must not exceed 255 characters.';
  end if;

  -- Same lock order as book_appointment: patient first, then the slot.
  perform 1 from patient where patient_id = p_patient_id for update;
  select * into v_slot from appointment_slot where slot_id = p_slot_id for update;
  if not found then
    raise exception '[SC] This appointment time no longer exists.';
  end if;
  if v_slot.slot_status::text <> 'OPEN' then
    raise exception '[SC] This appointment time is not open for booking.';
  end if;
  if v_slot.slot_end <= v_now then
    raise exception '[SC] This appointment time has already passed.';
  end if;

  select count(*) into v_booked from appointment
   where slot_id = p_slot_id and booking_status::text in ('BOOKED', 'CONFIRMED');
  if v_booked >= v_slot.capacity then
    raise exception '[SC] This appointment time is fully booked.';
  end if;

  if exists (select 1 from appointment
              where slot_id = p_slot_id and patient_id = p_patient_id
                and booking_status::text in ('BOOKED', 'CONFIRMED')) then
    raise exception '[SC] This patient is already booked for this time.';
  end if;

  select max_active_appointments into v_max from clinic_setting
   where is_active = true order by setting_id limit 1;
  select count(*) into v_active from appointment
   where patient_id = p_patient_id and booking_status::text in ('BOOKED', 'CONFIRMED');
  if v_max is not null and v_active >= v_max then
    raise exception '[SC] This patient has reached the maximum number of active appointments.';
  end if;

  loop
    v_code := upper(substr(replace(gen_random_uuid()::text, '-', ''), 1, 10));
    exit when not exists (select 1 from appointment where checkin_code = v_code);
  end loop;

  insert into appointment (patient_id, slot_id, booking_status, visit_reason,
                           booking_channel, booked_at, checkin_code)
  values (p_patient_id, p_slot_id, 'BOOKED', nullif(trim(p_visit_reason), ''),
          'WALK_IN', v_now, v_code)
  returning appointment_id into v_id;

  if v_booked + 1 >= v_slot.capacity then
    update appointment_slot set slot_status = 'FULL' where slot_id = p_slot_id;
  end if;

  insert into appointment_event_log (appointment_id, event_type, old_value, new_value, actor_user_id, event_at)
  values (v_id, 'BOOKED', null, 'Slot ID ' || p_slot_id || ' booked by staff (walk-in)',
          public.current_user_id(), v_now);

  return json_build_object('appointment_id', v_id, 'checkin_code', v_code);
end;
$$;

revoke execute on function public.staff_book_appointment(integer, integer, text) from public, anon, authenticated;
grant execute on function public.staff_book_appointment(integer, integer, text) to authenticated;

-- ---------------------------------------------------------------- 2
do $$
begin
  if exists (select 1 from pg_constraint
             where conrelid = 'public.appointment_slot'::regclass
               and conname = 'appointment_slot_slot_start_key') then
    alter table public.appointment_slot drop constraint appointment_slot_slot_start_key;
  end if;
  if not exists (select 1 from pg_constraint
                 where conrelid = 'public.appointment_slot'::regclass
                   and conname = 'appointment_slot_doctor_start_key') then
    alter table public.appointment_slot
      add constraint appointment_slot_doctor_start_key unique (doctor_id, slot_start);
  end if;
end $$;

-- ---------------------------------------------------------------- 3
create or replace function public.get_reschedule_slots(p_appointment_id integer)
returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_now      timestamp := now() at time zone 'Asia/Kuala_Lumpur';
  v_patient  integer;
  v_appt     record;
  v_cutoff   integer;
begin
  select p.patient_id into v_patient from patient p
  join user_account u on u.user_id = p.user_id
  where u.user_id = public.current_user_id() and u.role::text = 'PATIENT';
  if v_patient is null then
    raise exception '[SC] Only patients can reschedule appointments.';
  end if;

  select a.appointment_id, a.slot_id, a.booking_status::text as status, a.visit_reason,
         s.slot_start, s.slot_end, s.doctor_id, d.full_name as doctor_name, d.specialization
    into v_appt
  from appointment a
  join appointment_slot s on s.slot_id = a.slot_id
  join doctor d on d.doctor_id = s.doctor_id
  where a.appointment_id = p_appointment_id and a.patient_id = v_patient;
  if not found then
    raise exception '[SC] Appointment not found.';
  end if;

  select cancel_cutoff_hours into v_cutoff from clinic_setting
   where is_active = true order by setting_id limit 1;

  return jsonb_build_object(
    'current', jsonb_build_object(
      'appointment_id', v_appt.appointment_id, 'slot_id', v_appt.slot_id,
      'booking_status', v_appt.status, 'visit_reason', v_appt.visit_reason,
      'slot_start', v_appt.slot_start, 'slot_end', v_appt.slot_end,
      'doctor_id', v_appt.doctor_id, 'doctor_name', v_appt.doctor_name,
      'specialization', v_appt.specialization),
    'cutoff_hours', v_cutoff,
    'change_until', case when v_cutoff is null then null
                         else v_appt.slot_start - make_interval(hours => v_cutoff) end,
    'now', v_now,
    'slots', coalesce((
      select jsonb_agg(jsonb_build_object(
               'slot_id', s.slot_id, 'doctor_id', s.doctor_id,
               'doctor_name', d.full_name, 'specialization', d.specialization,
               'slot_start', s.slot_start, 'slot_end', s.slot_end,
               'slot_status', s.slot_status::text,
               'spots_left', greatest(s.capacity - coalesce(b.booked, 0), 0))
             order by s.slot_start, d.full_name)
      from appointment_slot s
      join doctor d on d.doctor_id = s.doctor_id and d.is_active
      left join (select slot_id, count(*)::integer as booked from appointment
                 where booking_status::text in ('BOOKED', 'CONFIRMED') group by slot_id) b
             on b.slot_id = s.slot_id
      where s.slot_status::text in ('OPEN', 'FULL')
        and s.slot_start > v_now
        and s.slot_start < (v_now::date + 14)
    ), '[]'::jsonb));
end;
$$;

revoke execute on function public.get_reschedule_slots(integer) from public, anon;
grant execute on function public.get_reschedule_slots(integer) to authenticated;

-- Check: the three fixes are in place.
select
  (select pg_get_functiondef('public.staff_book_appointment(integer,integer,text)'::regprocedure) like '%WALK_IN%')
    as walk_in_fixed,
  exists (select 1 from pg_constraint where conname = 'appointment_slot_doctor_start_key')
    as slot_time_per_doctor,
  to_regprocedure('public.get_reschedule_slots(integer)') is not null
    as reschedule_slots_ready;
