-- ============================================================================
-- SmartCare chatbot (Module 6), PART A: functions and FAQ entries.
-- Run in the Supabase SQL Editor. Safe to run more than once.
-- Then run supabase/chatbot_tests.sql. Part B (Row Level Security) is
-- supabase/chatbot_module_rls.sql. Undo: supabase/chatbot_rollback.sql.
--
-- Found on the live database (chatbot_preflight.sql, 2026-12-13):
-- * chat_session / chat_message: RLS on (from reports_module_rls.sql), readers are the
--   patient (own rows) and ADMIN, authenticated may only SELECT. Kept as it is.
-- * chat_message has intent_source (OWN_MODEL / AI_API / RULE_FALLBACK) and
--   sender_type USER / BOT. 188 demo rows from reports_demo_seed.sql are there.
-- * faq: RLS OFF and anon / authenticated hold every right. Fixed in part B.
-- * clinic_setting: one row (setting_id = 1) with cancel_cutoff_hours,
--   grace_period_minutes, max_active_appointments, phone_number.
--
-- What part A adds:
-- * start_chat_session()   patient starts a chat, returns the new session_id
-- * log_chat_message(...)  saves one message of the caller's own session, hides long
--                          numbers (IC, phone) and email addresses first
-- * get_chat_faq()         active FAQ entries with the clinic's numbers filled in
-- * chat_mask_text(text)   internal helper used by log_chat_message
-- * 15 FAQ entries (English and Malay, generic content)
-- Times: chat_message.sent_at / chat_session.started_at keep their default now()
-- (stored as UTC like the rest of the reports, shown in Asia/Kuala_Lumpur).
-- ============================================================================

-- ---------------------------------------------------------------------------
-- 1. Hide personal numbers and email addresses in chat text.
--    8 or more digits, even with single spaces or dashes between them
--    (990101-05-5591, 012-345 6789, 0123456789) and anything that looks like an email.
-- ---------------------------------------------------------------------------
create or replace function public.chat_mask_text(p_text text) returns text
language sql immutable set search_path = public as $$
  select regexp_replace(
           regexp_replace(coalesce(p_text, ''),
                          '[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}', '[email hidden]', 'g'),
           '\d(?:[ -]?\d){7,}', '[number hidden]', 'g');
$$;

-- ---------------------------------------------------------------------------
-- 2. Start a chat (patients only). Earlier open chats of the same patient are closed.
-- ---------------------------------------------------------------------------
create or replace function public.start_chat_session() returns integer
language plpgsql security definer set search_path = public as $$
declare
  v_user integer := public.current_user_id();
  v_id integer;
begin
  if v_user is null then
    raise exception '[SC] Please log in again.';
  end if;
  if coalesce(public.current_role_name(), '') <> 'PATIENT' then
    raise exception '[SC] The SmartCare Assistant is available for patients only.';
  end if;
  if (select count(*) from chat_session
      where user_id = v_user and started_at > localtimestamp - interval '1 hour') >= 30 then
    raise exception '[SC] Too many chats started. Please try again later.';
  end if;

  update chat_session set ended_at = localtimestamp
  where user_id = v_user and ended_at is null;

  insert into chat_session (user_id) values (v_user)
  returning session_id into v_id;
  return v_id;
end;
$$;

-- ---------------------------------------------------------------------------
-- 3. Save one chat message. Only into the caller's own session; labels are checked
--    so no free text (and no personal data) can hide in them.
-- ---------------------------------------------------------------------------
create or replace function public.log_chat_message(
  p_session_id integer,
  p_sender text,
  p_text text,
  p_intent text default null,
  p_confidence numeric default null,
  p_outcome text default null,
  p_source text default null
) returns integer
language plpgsql security definer set search_path = public as $$
declare
  v_user integer := public.current_user_id();
  v_sender text := upper(trim(coalesce(p_sender, '')));
  v_text text := trim(coalesce(p_text, ''));
  v_intent text := nullif(upper(trim(coalesce(p_intent, ''))), '');
  v_outcome text := nullif(upper(trim(coalesce(p_outcome, ''))), '');
  v_source text := nullif(upper(trim(coalesce(p_source, ''))), '');
  v_id integer;
begin
  if v_user is null then
    raise exception '[SC] Please log in again.';
  end if;
  if p_session_id is null or not exists (
       select 1 from chat_session where session_id = p_session_id and user_id = v_user) then
    raise exception '[SC] Chat not found. Please open the assistant again.';
  end if;
  if v_sender not in ('USER', 'BOT') then
    raise exception '[SC] Unknown message sender.';
  end if;
  if v_text = '' then
    raise exception '[SC] The message is empty.';
  end if;
  if length(v_text) > (case when v_sender = 'USER' then 300 else 2000 end) then
    raise exception '[SC] The message is too long.';
  end if;
  if v_intent is not null and v_intent not in (
       'BOOK', 'CANCEL', 'VIEW_APPOINTMENTS', 'CLINIC_INFO', 'FAQ', 'GREETING', 'FALLBACK',
       'RESCHEDULE', 'HUMAN_HELP') then
    raise exception '[SC] Unknown intent.';
  end if;
  if p_confidence is not null and (p_confidence < 0 or p_confidence > 1) then
    raise exception '[SC] Confidence must be between 0 and 1.';
  end if;
  if v_outcome is not null and v_outcome !~ '^[A-Z_]{1,40}$' then
    raise exception '[SC] Unknown outcome.';
  end if;
  if v_source is not null and v_source not in ('OWN_MODEL', 'AI_API', 'RULE_FALLBACK') then
    raise exception '[SC] Unknown intent source.';
  end if;
  if (select count(*) from chat_message
      where session_id = p_session_id and sent_at > localtimestamp - interval '1 minute') >= 60 then
    raise exception '[SC] Too many messages. Please wait a moment.';
  end if;

  insert into chat_message (session_id, sender_type, message_text, predicted_intent,
                            intent_confidence, action_outcome, intent_source)
  values (p_session_id, v_sender, public.chat_mask_text(v_text), v_intent,
          round(p_confidence, 3), v_outcome, v_source)
  returning message_id into v_id;
  return v_id;
end;
$$;

-- ---------------------------------------------------------------------------
-- 4. FAQ entries for the chat, with the clinic's current numbers filled in.
--    Placeholders in faq.answer: {cancel_cutoff_hours} {grace_period_minutes}
--    {max_active_appointments} {clinic_phone} {clinic_name}.
--    Security invoker: the faq table's own RLS decides what the caller sees.
-- ---------------------------------------------------------------------------
create or replace function public.get_chat_faq() returns jsonb
language sql stable set search_path = public as $$
  with s as (
    select clinic_name, phone_number, cancel_cutoff_hours, grace_period_minutes, max_active_appointments
    from clinic_setting where is_active order by setting_id limit 1
  )
  select coalesce(jsonb_agg(jsonb_build_object(
           'faq_id', f.faq_id,
           'category', f.category,
           'question', f.question,
           'answer',
             replace(replace(replace(replace(replace(f.answer,
               '{cancel_cutoff_hours}', coalesce((select cancel_cutoff_hours::text from s), '24')),
               '{grace_period_minutes}', coalesce((select grace_period_minutes::text from s), '15')),
               '{max_active_appointments}', coalesce((select max_active_appointments::text from s), '1')),
               '{clinic_phone}', coalesce((select nullif(trim(phone_number), '') from s), 'the clinic')),
               '{clinic_name}', coalesce((select clinic_name from s), 'the clinic'))
         ) order by f.faq_id), '[]'::jsonb)
  from faq f
  where f.is_active;
$$;

-- ---------------------------------------------------------------------------
-- 5. Who may run what. Supabase grants EXECUTE to anon and authenticated directly,
--    so revoke from all three, then grant back exactly what is needed.
-- ---------------------------------------------------------------------------
revoke execute on function public.chat_mask_text(text) from public, anon, authenticated;
revoke execute on function public.start_chat_session() from public, anon, authenticated;
revoke execute on function public.log_chat_message(integer, text, text, text, numeric, text, text)
  from public, anon, authenticated;
revoke execute on function public.get_chat_faq() from public, anon, authenticated;

grant execute on function public.start_chat_session() to authenticated;
grant execute on function public.log_chat_message(integer, text, text, text, numeric, text, text) to authenticated;
grant execute on function public.get_chat_faq() to authenticated;

-- ---------------------------------------------------------------------------
-- 6. FAQ entries. Generic content, English then Malay. Added only when no row with the
--    same category exists, so running this again does not duplicate them.
--    Staff can edit them later (part B lets STAFF and ADMIN insert and update).
-- ---------------------------------------------------------------------------
insert into public.faq (category, question, answer)
select v.category, v.question, v.answer
from (values
  ('BOOKING',
   'How do I book an appointment? / Macam mana nak buat temujanji?',
   'Tap Book on the home screen, pick a day, a doctor and a free time, then press Confirm. You can also ask me, for example "book a doctor tomorrow".' || chr(10) ||
   'Tekan Book di skrin utama, pilih hari, doktor dan masa yang kosong, kemudian tekan Confirm. Anda juga boleh tanya saya, contohnya "nak book doktor esok".'),
  ('CANCEL_POLICY',
   'How do I cancel, and until when? / Macam mana nak batal temujanji, dan sampai bila?',
   'Open My Appointments and tap Cancel, or tell me "cancel my appointment". You can cancel up to {cancel_cutoff_hours} hours before the appointment. After that, please call the clinic at {clinic_phone}.' || chr(10) ||
   'Buka My Appointments dan tekan Cancel, atau beritahu saya "batal temujanji saya". Anda boleh batal sehingga {cancel_cutoff_hours} jam sebelum temujanji. Selepas itu, sila hubungi klinik di {clinic_phone}.'),
  ('RESCHEDULE',
   'How do I change my appointment time? / Macam mana nak tukar masa temujanji?',
   'Open My Appointments, choose the booking and tap Reschedule to pick a new free time. Changes close {cancel_cutoff_hours} hours before the appointment.' || chr(10) ||
   'Buka My Appointments, pilih tempahan dan tekan Reschedule untuk pilih masa baru. Perubahan ditutup {cancel_cutoff_hours} jam sebelum temujanji.'),
  ('CHECK_IN',
   'How do I check in at the clinic? / Macam mana nak check in di klinik?',
   'When you arrive, show your check-in code at the counter. You find the code on your appointment in My Appointments.' || chr(10) ||
   'Bila sampai, tunjukkan kod check-in anda di kaunter. Kod itu ada pada temujanji anda di My Appointments.'),
  ('CHECK_IN_CODE',
   'What is the check-in code and where do I find it? / Apa itu kod check-in dan di mana saya boleh jumpa?',
   'It is a short code made for each booking. You see it right after booking and on each appointment in My Appointments. Do not share it with others.' || chr(10) ||
   'Ia kod pendek untuk setiap tempahan. Anda nampak kod itu sejurus selepas tempahan dan pada setiap temujanji di My Appointments. Jangan kongsi dengan orang lain.'),
  ('WHAT_TO_BRING',
   'What should I bring to my appointment? / Apa yang perlu dibawa semasa temujanji?',
   'Bring your IC or passport, your check-in code, the medicine you are taking now, and old medical letters or results if you have them.' || chr(10) ||
   'Bawa IC atau pasport, kod check-in, ubat yang sedang anda ambil, dan surat atau keputusan perubatan lama jika ada.'),
  ('OPENING_HOURS',
   'What are the clinic opening hours? / Klinik buka pukul berapa?',
   'Monday to Friday 9:00 am to 5:00 pm, Saturday 9:00 am to 1:00 pm. Closed on Sunday and public holidays. If you are unsure, call {clinic_phone}.' || chr(10) ||
   'Isnin hingga Jumaat 9:00 pagi hingga 5:00 petang, Sabtu 9:00 pagi hingga 1:00 tengah hari. Tutup pada hari Ahad dan cuti umum. Jika tidak pasti, hubungi {clinic_phone}.'),
  ('ARRIVE_EARLY',
   'How early should I arrive? / Berapa awal saya patut sampai?',
   'Please arrive about 10 minutes before your appointment time so you can check in.' || chr(10) ||
   'Sila sampai kira-kira 10 minit sebelum masa temujanji supaya anda sempat check in.'),
  ('LATE_GRACE',
   'What if I am late? / Kalau saya lambat macam mana?',
   'Your booking is kept for {grace_period_minutes} minutes after the start time. If you will be later than that, please call {clinic_phone}.' || chr(10) ||
   'Tempahan anda disimpan selama {grace_period_minutes} minit selepas masa mula. Jika anda akan lebih lambat, sila hubungi {clinic_phone}.'),
  ('NO_SHOW',
   'What happens if I do not come? / Apa jadi kalau saya tidak datang?',
   'If you do not check in within {grace_period_minutes} minutes and did not cancel, the booking can be marked as a no-show and the time is given to other patients. Please cancel early if you cannot come.' || chr(10) ||
   'Jika anda tidak check in dalam {grace_period_minutes} minit dan tidak membatalkan, tempahan boleh ditanda sebagai tidak hadir dan masa itu diberi kepada pesakit lain. Sila batal awal jika tidak dapat datang.'),
  ('BOOKING_LIMIT',
   'How many appointments can I have at once? / Berapa banyak temujanji boleh saya ada?',
   'You can have up to {max_active_appointments} active appointment(s) at a time. Attend or cancel one before you book another.' || chr(10) ||
   'Anda boleh ada sehingga {max_active_appointments} temujanji aktif pada satu masa. Hadiri atau batalkan satu sebelum membuat tempahan baru.'),
  ('WALK_IN',
   'Can I come without an appointment? / Boleh datang tanpa temujanji?',
   'Walk-in patients are seen when there is a free time, and staff can book it for you at the counter. Booking in the app is faster.' || chr(10) ||
   'Pesakit tanpa temujanji akan dilihat jika ada masa kosong, dan staf boleh membuat tempahan untuk anda di kaunter. Tempahan melalui aplikasi lebih cepat.'),
  ('CHANGE_PHONE',
   'How do I change my phone number? / Macam mana nak tukar nombor telefon?',
   'Open Profile from the bottom bar, tap Edit next to your phone number, type the new number and save.' || chr(10) ||
   'Buka Profile di bar bawah, tekan Edit di sebelah nombor telefon, taip nombor baru dan simpan.'),
  ('FORGOT_PASSWORD',
   'I forgot my password. What do I do? / Saya lupa kata laluan. Apa perlu buat?',
   'On the login screen tap Forgot password, enter your email, type the code we send you and choose a new password. If the email does not arrive, check your spam folder.' || chr(10) ||
   'Di skrin log masuk tekan Forgot password, masukkan emel anda, taip kod yang kami hantar dan pilih kata laluan baru. Jika emel tidak sampai, semak folder spam.'),
  ('MEDICAL_ADVICE',
   'Can the assistant give medical advice? / Boleh pembantu ini beri nasihat perubatan?',
   'No. I can''t give medical advice. Please see a doctor or call the clinic at {clinic_phone}. In an emergency, call 999.' || chr(10) ||
   'Tidak. Saya tidak boleh memberi nasihat perubatan. Sila jumpa doktor atau hubungi klinik di {clinic_phone}. Jika kecemasan, hubungi 999.')
) as v(category, question, answer)
where not exists (select 1 from public.faq f where f.category = v.category);

-- Quick look after running (optional):
-- select category, left(question, 60) as question, is_active from public.faq order by faq_id;
