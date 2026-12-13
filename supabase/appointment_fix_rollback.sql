-- ============================================================================
-- SmartCare: UNDO appointment_fix.sql.
-- 1. Puts back the original staff_book_appointment from appointment_extras.sql.
-- 2. Makes slot_start unique on its own again. This FAILS (and changes nothing)
--    if two doctors already have a slot at the same time; remove one first.
-- 3. Removes get_reschedule_slots (the new Reschedule screen then shows an error).
-- ============================================================================
begin;

drop function if exists public.get_reschedule_slots(integer);

alter table public.appointment_slot drop constraint if exists appointment_slot_doctor_start_key;
alter table public.appointment_slot add constraint appointment_slot_slot_start_key unique (slot_start);

create or replace function public.staff_book_appointment(
  p_patient_id integer,
  p_slot_id integer,
  p_visit_reason text default ''
)
returns json
language plpgsql security definer set search_path = public as $$
declare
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

  -- Lock the slot so two bookings cannot take the last place together.
  select * into v_slot from appointment_slot where slot_id = p_slot_id for update;
  if not found then
    raise exception '[SC] This appointment time no longer exists.';
  end if;
  if v_slot.slot_status::text <> 'OPEN' then
    raise exception '[SC] This appointment time is not open for booking.';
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

  select max_active_appointments into v_max from clinic_setting where setting_id = 1;
  select count(*) into v_active from appointment
   where patient_id = p_patient_id and booking_status::text in ('BOOKED', 'CONFIRMED');
  if v_max is not null and v_active >= v_max then
    raise exception '[SC] This patient has reached the maximum number of active appointments.';
  end if;

  v_code := upper(substr(md5(random()::text || clock_timestamp()::text), 1, 10));

  insert into appointment (patient_id, slot_id, booking_status, visit_reason, checkin_code)
  values (p_patient_id, p_slot_id, 'BOOKED', nullif(trim(p_visit_reason), ''), v_code)
  returning appointment_id into v_id;

  return json_build_object('appointment_id', v_id, 'checkin_code', v_code);
end;
$$;

revoke execute on function public.staff_book_appointment(integer, integer, text) from public, anon, authenticated;
grant execute on function public.staff_book_appointment(integer, integer, text) to authenticated;

commit;
