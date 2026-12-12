-- ============================================================================
-- SmartCare chatbot: ROLLBACK. Use only if the chatbot SQL breaks something.
-- Run the parts you need, in order, in the Supabase SQL Editor. Safe to run more than once.
-- ============================================================================

-- ---------------------------------------------------------------------------
-- Undo PART B (chatbot_module_rls.sql): faq goes back to RLS off.
-- anon does NOT get its old rights back (it could delete every FAQ before);
-- logged-in users keep reading, staff keep editing.
-- ---------------------------------------------------------------------------
drop policy if exists "chatbot faq read" on public.faq;
drop policy if exists "chatbot faq insert" on public.faq;
drop policy if exists "chatbot faq update" on public.faq;
alter table public.faq disable row level security;
grant select, insert, update on table public.faq to authenticated;

-- The task file also lists turning RLS off on chat_session and chat_message. Part B did not
-- change them (their RLS came from reports_module_rls.sql), and turning it off would let any
-- logged-in user read every chat. Only run these two lines if you really need to:
-- alter table public.chat_session disable row level security;
-- alter table public.chat_message disable row level security;

-- ---------------------------------------------------------------------------
-- Undo PART A (chatbot_module.sql): remove the functions and the FAQ entries it added.
-- Chat rows already saved stay (they are only readable by their patient and ADMIN).
-- ---------------------------------------------------------------------------
drop function if exists public.start_chat_session();
drop function if exists public.log_chat_message(integer, text, text, text, numeric, text, text);
drop function if exists public.get_chat_faq();
drop function if exists public.chat_mask_text(text);

delete from public.faq
where updated_by_staff_id is null
  and category in ('BOOKING', 'CANCEL_POLICY', 'RESCHEDULE', 'CHECK_IN', 'CHECK_IN_CODE',
                   'WHAT_TO_BRING', 'OPENING_HOURS', 'ARRIVE_EARLY', 'LATE_GRACE', 'NO_SHOW',
                   'BOOKING_LIMIT', 'WALK_IN', 'CHANGE_PHONE', 'FORGOT_PASSWORD', 'MEDICAL_ADVICE');

select 'Chatbot SQL rolled back.' as result;
