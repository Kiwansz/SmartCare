-- ============================================================================
-- SmartCare Reports module, STAGE B: Row Level Security and grants.
-- Run AFTER reports_module.sql and reports_tests.sql passed. Safe to run more than once.
-- The rollback for this stage is at the bottom (commented out).
--
-- Found on the live database (preflight 2, 2026-12-11):
-- * medical_history: RLS OFF and the anon key (inside every app copy) could read,
--   insert, update, delete and truncate it.
-- * feedback: RLS on with correct SELECT policies, but anon and authenticated still
--   held write grants (only RLS stopped them).
-- * chat_message / chat_session: RLS off, anon had every right.
-- * clinic_setting: RLS off, anon could update or truncate it (the admin panel saves
--   it with the service key, the app only reads it).
-- * Views clinic_feedback, clinic_attendance, clinic_follow_up, clinic_reminder run as
--   their owner, so they skipped RLS on the tables under them. Only database functions
--   use them (checked: neither app reads them).
--
-- Rules after this file:
-- * Nobody writes feedback, medical_history or chat_message directly; writes go
--   through security definer functions (submit_feedback, save_consultation, and the
--   chatbot's logging function when it exists).
-- * feedback: patient reads own (existing policies), clinic roles read all.
-- * medical_history: patient reads own, DOCTOR / STAFF / ADMIN read all.
-- * chat: a user reads their own sessions and messages, ADMIN reads all.
-- * anon: nothing on these tables; public statistics only through
--   get_public_clinic_stats and get_feedback_summary.
--
-- Tell the group: prescription, prescription_item, medical_document and faq are also
-- open to anon with RLS off. They belong to other modules, so they are NOT changed here.
-- ============================================================================

-- ---------------------------------------------------------------------------
-- feedback (existing SELECT policies are kept: "feedback own" / "feedback clinic"
-- and their duplicates "feedback read own" / "feedback read clinic").
-- ---------------------------------------------------------------------------
alter table public.feedback enable row level security;
revoke all on table public.feedback from anon;
revoke insert, update, delete, truncate, references, trigger on table public.feedback from authenticated;
grant select on table public.feedback to authenticated;

-- ---------------------------------------------------------------------------
-- medical_history
-- ---------------------------------------------------------------------------
alter table public.medical_history enable row level security;
revoke all on table public.medical_history from anon;
revoke insert, update, delete, truncate, references, trigger on table public.medical_history from authenticated;
grant select on table public.medical_history to authenticated;

drop policy if exists "reports medical_history own" on public.medical_history;
create policy "reports medical_history own" on public.medical_history
  for select to authenticated
  using (patient_id in (select p.patient_id from public.patient p where p.user_id = public.current_user_id()));

drop policy if exists "reports medical_history clinic" on public.medical_history;
create policy "reports medical_history clinic" on public.medical_history
  for select to authenticated
  using (coalesce(public.current_role_name(), '') in ('DOCTOR', 'STAFF', 'ADMIN'));

-- ---------------------------------------------------------------------------
-- chat_session / chat_message (no rows yet; the chatbot must log through a
-- security definer function that also fills chat_message.intent_source)
-- ---------------------------------------------------------------------------
alter table public.chat_session enable row level security;
alter table public.chat_message enable row level security;
revoke all on table public.chat_session, public.chat_message from anon;
revoke insert, update, delete, truncate, references, trigger
  on table public.chat_session, public.chat_message from authenticated;
grant select on table public.chat_session, public.chat_message to authenticated;

drop policy if exists "reports chat_session own" on public.chat_session;
create policy "reports chat_session own" on public.chat_session
  for select to authenticated
  using (user_id = public.current_user_id() or coalesce(public.current_role_name(), '') = 'ADMIN');

drop policy if exists "reports chat_message own" on public.chat_message;
create policy "reports chat_message own" on public.chat_message
  for select to authenticated
  using (coalesce(public.current_role_name(), '') = 'ADMIN'
         or session_id in (select s.session_id from public.chat_session s
                           where s.user_id = public.current_user_id()));

-- ---------------------------------------------------------------------------
-- clinic_setting: keep reading open (clinic name and phone are public facts),
-- stop writes from the app keys. The admin panel writes with the service key.
-- ---------------------------------------------------------------------------
revoke insert, update, delete, truncate, references, trigger on table public.clinic_setting from anon, authenticated;
grant select on table public.clinic_setting to anon, authenticated;

-- ---------------------------------------------------------------------------
-- Compatibility views: make them respect the caller's RLS, and close them to the
-- app keys (security definer functions still use them as the owner).
-- ---------------------------------------------------------------------------
do $$
declare
  v text;
begin
  foreach v in array array['clinic_feedback', 'clinic_attendance', 'clinic_follow_up', 'clinic_reminder'] loop
    if exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
               where n.nspname = 'public' and c.relname = v and c.relkind = 'v') then
      execute format('alter view public.%I set (security_invoker = true)', v);
      execute format('revoke all on table public.%I from anon, authenticated', v);
    end if;
  end loop;
end $$;

-- ---------------------------------------------------------------------------
-- Checks: stops with an error if anything is still open.
-- ---------------------------------------------------------------------------
do $$
declare
  t text;
begin
  foreach t in array array['feedback', 'medical_history', 'chat_message', 'chat_session',
                           'patient', 'appointment'] loop
    assert not has_table_privilege('anon', 'public.' || t, 'insert'), 'anon can still insert into ' || t;
    assert not has_table_privilege('anon', 'public.' || t, 'update'), 'anon can still update ' || t;
    assert not has_table_privilege('anon', 'public.' || t, 'delete'), 'anon can still delete from ' || t;
    assert (select relrowsecurity from pg_class where oid = ('public.' || t)::regclass), 'RLS is off on ' || t;
  end loop;
  foreach t in array array['feedback', 'medical_history', 'chat_message', 'chat_session'] loop
    assert not has_table_privilege('anon', 'public.' || t, 'select'), 'anon can still read ' || t;
    assert not has_table_privilege('authenticated', 'public.' || t, 'insert'), 'logged-in users can still insert into ' || t;
  end loop;
  assert not has_table_privilege('anon', 'public.clinic_setting', 'update'), 'anon can still change clinic_setting';
  assert not has_table_privilege('anon', 'public.clinic_feedback', 'select'), 'anon can still read clinic_feedback';
  raise notice 'STAGE B CHECKS PASSED';
end $$;

-- Optional extra check in the SQL Editor, as the anon role (expect 0 rows each, or a
-- "permission denied" error for the tables anon has no grant on):
--   begin;
--   set local role anon;
--   select count(*) from public.patient;
--   select count(*) from public.appointment;
--   rollback;

-- ============================================================================
-- ROLLBACK of stage B (puts the grants back as they were on 2026-12-11).
-- ============================================================================
-- drop policy if exists "reports medical_history own" on public.medical_history;
-- drop policy if exists "reports medical_history clinic" on public.medical_history;
-- drop policy if exists "reports chat_session own" on public.chat_session;
-- drop policy if exists "reports chat_message own" on public.chat_message;
-- alter table public.medical_history disable row level security;
-- alter table public.chat_session disable row level security;
-- alter table public.chat_message disable row level security;
-- grant all on table public.feedback, public.medical_history, public.chat_session,
--   public.chat_message, public.clinic_setting to anon, authenticated;
-- alter view public.clinic_feedback set (security_invoker = false);
-- alter view public.clinic_attendance set (security_invoker = false);
-- alter view public.clinic_follow_up set (security_invoker = false);
-- alter view public.clinic_reminder set (security_invoker = false);
-- grant all on table public.clinic_feedback, public.clinic_attendance,
--   public.clinic_follow_up, public.clinic_reminder to anon, authenticated;
