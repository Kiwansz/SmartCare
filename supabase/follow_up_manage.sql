-- ============================================================================
-- SmartCare: manage follow-ups (edit, delete, change a saved result).
-- Run once in the Supabase SQL Editor. Safe to run more than once.
--
-- Needs current_role_name() from phase2_security_A_functions.sql.
--
-- The app works without this file: "Edit", "Delete" and "Change result" on the
-- Follow-ups screen only start working once these functions exist.
--
-- Uses only these follow_up columns (the same ones the app already reads):
--   follow_up(follow_up_id, appointment_id, follow_up_type, assigned_staff_id,
--             due_date, follow_up_status, result_note, new_appointment_id)
-- follow_up_type and follow_up_status may be enums or text; the updates below
-- pass them as quoted literals so they work with either.
-- ============================================================================

-- STAFF, DOCTOR or ADMIN.
create or replace function public.sc_is_clinic_staff() returns boolean
language sql stable security definer set search_path = public as $$
  select coalesce(public.current_role_name() in ('STAFF', 'DOCTOR', 'ADMIN'), false);
$$;

-- Change how, by whom and by when an OPEN follow-up is done.
-- The visit (appointment) is fixed: delete and create a new one for another visit.
create or replace function public.update_follow_up(
  p_follow_up_id integer,
  p_type text,
  p_staff_id integer,
  p_due_date date
)
returns void
language plpgsql security definer set search_path = public as $$
declare
  v_row  follow_up%rowtype;
  v_type text := upper(trim(coalesce(p_type, '')));
begin
  if not public.sc_is_clinic_staff() then
    raise exception '[SC] Only clinic staff can edit a follow-up.';
  end if;

  select * into v_row from follow_up where follow_up_id = p_follow_up_id for update;
  if not found then
    raise exception '[SC] This follow-up no longer exists.';
  end if;
  if v_row.follow_up_status::text in ('COMPLETED', 'UNSUCCESSFUL') then
    raise exception '[SC] This follow-up already has a result. Reopen it before editing.';
  end if;

  if v_type not in ('CALL', 'SMS', 'REVISIT') then
    raise exception '[SC] Choose call, SMS or revisit.';
  end if;
  if v_row.new_appointment_id is not null and v_type <> 'REVISIT' then
    raise exception '[SC] This revisit is already linked to an appointment, so it must stay a revisit.';
  end if;

  if not exists (select 1 from staff where staff_id = p_staff_id) then
    raise exception '[SC] Choose a staff member to assign this to.';
  end if;

  if p_due_date is null then
    raise exception '[SC] Choose a due date.';
  end if;
  -- A past date is only allowed when it is the date the follow-up already had.
  if p_due_date < current_date and p_due_date is distinct from v_row.due_date::date then
    raise exception '[SC] The due date cannot be in the past.';
  end if;

  execute format(
    'update follow_up set follow_up_type = %L, assigned_staff_id = %s, due_date = %L where follow_up_id = %s',
    v_type, p_staff_id, p_due_date, p_follow_up_id
  );
end;
$$;

-- Remove a follow-up created by mistake (open or finished).
create or replace function public.delete_follow_up(p_follow_up_id integer)
returns void
language plpgsql security definer set search_path = public as $$
begin
  if not public.sc_is_clinic_staff() then
    raise exception '[SC] Only clinic staff can delete a follow-up.';
  end if;
  if not exists (select 1 from follow_up where follow_up_id = p_follow_up_id) then
    raise exception '[SC] This follow-up no longer exists.';
  end if;

  begin
    delete from follow_up where follow_up_id = p_follow_up_id;
  exception when foreign_key_violation then
    raise exception '[SC] This follow-up is used by another record, so it cannot be deleted.';
  end;
end;
$$;

-- Change a saved result: COMPLETED or UNSUCCESSFUL (with a note), or PENDING to
-- reopen it (the note is cleared). A linked revisit appointment is kept.
create or replace function public.change_follow_up_result(
  p_follow_up_id integer,
  p_status text,
  p_note text default ''
)
returns void
language plpgsql security definer set search_path = public as $$
declare
  v_status text := upper(trim(coalesce(p_status, '')));
  v_note   text := nullif(trim(coalesce(p_note, '')), '');
begin
  if not public.sc_is_clinic_staff() then
    raise exception '[SC] Only clinic staff can change a follow-up result.';
  end if;
  if not exists (select 1 from follow_up where follow_up_id = p_follow_up_id) then
    raise exception '[SC] This follow-up no longer exists.';
  end if;
  if v_status not in ('COMPLETED', 'UNSUCCESSFUL', 'PENDING') then
    raise exception '[SC] Choose completed, unsuccessful or reopen.';
  end if;
  if v_status = 'PENDING' then
    v_note := null;
  end if;

  execute format(
    'update follow_up set follow_up_status = %L, result_note = %L where follow_up_id = %s',
    v_status, v_note, p_follow_up_id
  );
end;
$$;

-- Who may call what: logged-in users only (each function checks the role itself).
revoke execute on function
  public.sc_is_clinic_staff(),
  public.update_follow_up(integer, text, integer, date),
  public.delete_follow_up(integer),
  public.change_follow_up_result(integer, text, text)
  from public, anon, authenticated;

grant execute on function
  public.sc_is_clinic_staff(),
  public.update_follow_up(integer, text, integer, date),
  public.delete_follow_up(integer),
  public.change_follow_up_result(integer, text, text)
  to authenticated;
