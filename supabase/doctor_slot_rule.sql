-- ============================================================================
-- SmartCare: no appointment slots for a doctor who is not ready yet.
-- A doctor is ready once they have logged in and replaced the temporary
-- password (user_account.last_login_at is set and must_change_password is false).
--
-- 1. list_slot_doctors(): staff and admins get every active doctor with a
--    "ready" flag, for the doctor picker on Manage slots. Read-only.
-- 2. A check on appointment_slot: when someone using the app adds a slot (or moves
--    one to another doctor), it is refused if that doctor is not ready.
--    Scripts run in the SQL Editor (no app login) are not affected.
-- Run once in the Supabase SQL Editor. Safe to run again.
-- ============================================================================

create or replace function public.slot_doctor_ready(p_doctor_id integer)
returns boolean
language sql stable security definer set search_path = public as $$
  select exists (
    select 1 from doctor d join user_account u on u.user_id = d.user_id
    where d.doctor_id = p_doctor_id and d.is_active
      and u.account_status = 'ACTIVE'
      and u.last_login_at is not null
      and u.must_change_password is false);
$$;
revoke execute on function public.slot_doctor_ready(integer) from public, anon, authenticated;

create or replace function public.list_slot_doctors()
returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  if not exists (select 1 from user_account
                 where user_id = public.current_user_id() and account_status = 'ACTIVE'
                   and role::text in ('STAFF', 'ADMIN')) then
    raise exception '[SC] Only clinic staff can manage slots.' using hint = 'NOT_ALLOWED';
  end if;
  return coalesce((
    select jsonb_agg(jsonb_build_object(
             'doctor_id', d.doctor_id,
             'full_name', d.full_name,
             'specialization', d.specialization,
             'ready', public.slot_doctor_ready(d.doctor_id))
           order by d.full_name)
    from doctor d
    where d.is_active
  ), '[]'::jsonb);
end;
$$;
revoke execute on function public.list_slot_doctors() from public, anon;
grant execute on function public.list_slot_doctors() to authenticated;

create or replace function public.slot_doctor_ready_check()
returns trigger
language plpgsql security definer set search_path = public as $$
begin
  -- Only app users (logged in through Supabase Auth); SQL Editor scripts pass.
  if public.current_user_id() is null then
    return new;
  end if;
  if tg_op = 'UPDATE' and new.doctor_id is not distinct from old.doctor_id then
    return new;
  end if;
  if not public.slot_doctor_ready(new.doctor_id) then
    raise exception '[SC] This doctor has not logged in and set their own password yet, so slots cannot be created for them.'
      using hint = 'DOCTOR_NOT_READY';
  end if;
  return new;
end;
$$;
revoke execute on function public.slot_doctor_ready_check() from public, anon, authenticated;

drop trigger if exists slot_doctor_ready on public.appointment_slot;
create trigger slot_doctor_ready
  before insert or update of doctor_id on public.appointment_slot
  for each row execute function public.slot_doctor_ready_check();

-- Check: each active doctor and whether slots can be made for them.
select d.full_name as doctor, public.slot_doctor_ready(d.doctor_id) as can_have_slots
from doctor d where d.is_active order by d.full_name;
