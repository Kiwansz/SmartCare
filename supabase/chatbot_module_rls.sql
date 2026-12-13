-- ============================================================================
-- SmartCare chatbot (Module 6), PART B: Row Level Security and grants.
-- Run AFTER chatbot_module.sql and after chatbot_tests.sql passed. Safe to run more than once.
-- Then run chatbot_tests.sql again (it checks RLS too once faq RLS is on).
-- Undo: supabase/chatbot_rollback.sql.
--
-- Rules after this file:
-- * faq: any logged-in user reads active rows; STAFF and ADMIN also see inactive rows and
--   may insert and update. Nobody deletes (set is_active = false instead). anon: nothing.
--   The admin web panel uses the service key, so it is not affected.
-- * chat_session / chat_message: unchanged readers (the patient's own rows, and ADMIN),
--   as decided by the owner. No direct insert, update or delete for anyone: writes go
--   through start_chat_session and log_chat_message. anon: nothing.
-- ============================================================================

-- ---------------------------------------------------------------------------
-- faq
-- ---------------------------------------------------------------------------
alter table public.faq enable row level security;
revoke all on table public.faq from anon, authenticated;
grant select, insert, update on table public.faq to authenticated;
revoke all on sequence public.faq_faq_id_seq from anon;
grant usage, select on sequence public.faq_faq_id_seq to authenticated;

drop policy if exists "chatbot faq read" on public.faq;
create policy "chatbot faq read" on public.faq
  for select to authenticated
  using (is_active or coalesce(public.current_role_name(), '') in ('STAFF', 'ADMIN'));

drop policy if exists "chatbot faq insert" on public.faq;
create policy "chatbot faq insert" on public.faq
  for insert to authenticated
  with check (coalesce(public.current_role_name(), '') in ('STAFF', 'ADMIN'));

drop policy if exists "chatbot faq update" on public.faq;
create policy "chatbot faq update" on public.faq
  for update to authenticated
  using (coalesce(public.current_role_name(), '') in ('STAFF', 'ADMIN'))
  with check (coalesce(public.current_role_name(), '') in ('STAFF', 'ADMIN'));

-- ---------------------------------------------------------------------------
-- chat_session / chat_message: make sure the Reports-module rules still hold.
-- The read policies "reports chat_session own" and "reports chat_message own" are kept.
-- ---------------------------------------------------------------------------
alter table public.chat_session enable row level security;
alter table public.chat_message enable row level security;
revoke all on table public.chat_session, public.chat_message from anon;
revoke insert, update, delete, truncate, references, trigger
  on table public.chat_session, public.chat_message from authenticated;
grant select on table public.chat_session, public.chat_message to authenticated;
revoke all on sequence public.chat_session_session_id_seq, public.chat_message_message_id_seq
  from anon, authenticated;

-- ---------------------------------------------------------------------------
-- Checks: stops with an error if anything is still open.
-- ---------------------------------------------------------------------------
do $$
declare
  t text;
begin
  foreach t in array array['faq', 'chat_session', 'chat_message'] loop
    if not (select relrowsecurity from pg_class where oid = ('public.' || t)::regclass) then
      raise exception 'RLS is still off on %', t;
    end if;
    if has_table_privilege('anon', 'public.' || t, 'select')
       or has_table_privilege('anon', 'public.' || t, 'insert')
       or has_table_privilege('anon', 'public.' || t, 'update')
       or has_table_privilege('anon', 'public.' || t, 'delete') then
      raise exception 'anon still has rights on %', t;
    end if;
    if has_table_privilege('authenticated', 'public.' || t, 'delete') then
      raise exception 'authenticated can still delete from %', t;
    end if;
  end loop;
  if has_table_privilege('authenticated', 'public.chat_message', 'insert')
     or has_table_privilege('authenticated', 'public.chat_session', 'insert') then
    raise exception 'authenticated can still insert chat rows directly';
  end if;
  if (select count(*) from pg_policies where schemaname = 'public' and tablename = 'faq'
      and policyname like 'chatbot faq %') <> 3 then
    raise exception 'faq policies missing';
  end if;
  if (select count(*) from pg_policies where schemaname = 'public'
      and policyname in ('reports chat_session own', 'reports chat_message own')) <> 2 then
    raise exception 'chat read policies from the Reports module are missing';
  end if;
  raise notice 'Chatbot RLS: all checks passed.';
end $$;

select 'Chatbot RLS installed. Now run chatbot_tests.sql again.' as result;
