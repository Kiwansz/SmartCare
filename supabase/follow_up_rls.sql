-- ============================================================================
-- SmartCare: Row Level Security for follow_up.
-- Run once in the Supabase SQL Editor. Safe to run more than once.
-- Undo: see the ROLLBACK block at the bottom.
--
-- Needs current_user_id() and current_role_name() from
-- phase2_security_A_functions.sql.
--
-- How the app touches follow_up (checked in the code, 2026-11-29):
--   Staff list    FollowUpRepository.load()      SELECT straight from the table
--   Create        rpc create_follow_up           (definition not in this repo)
--   Result        rpc record_follow_up_result    (definition not in this repo)
--   Link revisit  rpc link_follow_up_appointment (definition not in this repo)
--   Patient list  rpc my_follow_ups              (definition not in this repo)
--   Edit / delete / change result: follow_up_manage.sql (security definer)
--
-- The four older functions may run with the caller's rights, so the policies
-- below also allow what they need (staff INSERT and UPDATE, patients SELECT
-- their own rows).
--
-- What can take access AWAY (everything else only adds it):
--   * "enable row level security" - only matters if RLS was turned off by hand.
--   * the revokes at the end - not-logged-in users lose all access, and
--     logged-in users can no longer DELETE or TRUNCATE follow_up directly.
--     If another tool (for example an admin web panel) deletes follow-ups
--     straight from the table, it must use delete_follow_up() instead, or
--     use the ROLLBACK lines at the bottom.
--
-- Result:
--   STAFF, DOCTOR, ADMIN   read, create and update every follow-up
--   PATIENT                read only the follow-ups of their own visits
--   not logged in (anon)   nothing
--   delete                 only through delete_follow_up() (follow_up_manage.sql)
-- ============================================================================

-- Helpers. security definer so the policies never depend on the RLS of
-- user_account, patient or appointment, and never recurse.
create or replace function public.sc_is_clinic_staff() returns boolean
language sql stable security definer set search_path = public as $$
  select coalesce(public.current_role_name() in ('STAFF', 'DOCTOR', 'ADMIN'), false);
$$;

-- True when the appointment belongs to the signed-in patient.
create or replace function public.sc_owns_appointment(p_appointment_id integer) returns boolean
language sql stable security definer set search_path = public as $$
  select exists (
    select 1
    from appointment a
    join patient p on p.patient_id = a.patient_id
    where a.appointment_id = p_appointment_id
      and p.user_id = public.current_user_id()
  );
$$;

revoke execute on function public.sc_is_clinic_staff(), public.sc_owns_appointment(integer)
  from public, anon, authenticated;
grant execute on function public.sc_is_clinic_staff(), public.sc_owns_appointment(integer)
  to authenticated;

-- RLS on (001_link_auth_to_schema.sql already does this; repeated so this file stands alone).
alter table public.follow_up enable row level security;

-- ---------- clinic staff ----------
-- (select ...) around the helper lets Postgres run it once per query, not once per row.
drop policy if exists "clinic reads follow-ups" on public.follow_up;
create policy "clinic reads follow-ups" on public.follow_up
  for select to authenticated
  using ((select public.sc_is_clinic_staff()));

drop policy if exists "clinic creates follow-ups" on public.follow_up;
create policy "clinic creates follow-ups" on public.follow_up
  for insert to authenticated
  with check ((select public.sc_is_clinic_staff()));

drop policy if exists "clinic updates follow-ups" on public.follow_up;
create policy "clinic updates follow-ups" on public.follow_up
  for update to authenticated
  using ((select public.sc_is_clinic_staff()))
  with check ((select public.sc_is_clinic_staff()));

-- No delete policy on purpose: deleting goes through delete_follow_up().

-- ---------- patients ----------
drop policy if exists "patient reads own follow-ups" on public.follow_up;
create policy "patient reads own follow-ups" on public.follow_up
  for select to authenticated
  using (
    (select public.current_role_name()) = 'PATIENT'
    and public.sc_owns_appointment(appointment_id)
  );

-- ---------- table grants ----------
-- RLS filters rows; grants decide which operations are possible at all.
-- RLS does not cover TRUNCATE, so it is taken away here.
revoke all on table public.follow_up from anon;
revoke delete, truncate, references, trigger on table public.follow_up from authenticated;
grant select, insert, update on table public.follow_up to authenticated;

-- ============================================================================
-- CHECK (optional, read only): run after the file to see the policies.
--   select policyname, cmd, roles from pg_policies where tablename = 'follow_up';
--
-- ROLLBACK (only if something breaks; run these lines on their own):
--   drop policy if exists "clinic reads follow-ups"       on public.follow_up;
--   drop policy if exists "clinic creates follow-ups"     on public.follow_up;
--   drop policy if exists "clinic updates follow-ups"     on public.follow_up;
--   drop policy if exists "patient reads own follow-ups"  on public.follow_up;
--   grant delete on table public.follow_up to authenticated;
--   alter table public.follow_up disable row level security;  -- last resort
-- ============================================================================
