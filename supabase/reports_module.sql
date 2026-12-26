-- ============================================================================
-- SmartCare Reports module, STAGE A: columns and functions (no RLS changes).
-- docs/SMARTCARE_REPORTS_TASK.md sections 3 to 7.
--
-- Run in the Supabase SQL Editor. Safe to run more than once. Run
-- supabase/reports_tests.sql afterwards, then supabase/reports_module_rls.sql (stage B).
-- Undo with supabase/reports_rollback.sql.
--
-- Checked on the live database before writing (preflight, 2026-12-11):
-- * Server clock is UTC. Columns with default now() (feedback.submitted_at,
--   medical_history.recorded_at, follow_up.created_at, chat_message.sent_at,
--   user_account.created_at) hold UTC. Slot times hold Malaysia time.
-- * appointment.booked_at is mixed: book_appointment / reschedule_appointment write
--   Malaysia time (and log a BOOKED / RESCHEDULED event), staff_book_appointment uses
--   the UTC default. rpt_booked_at_kl() handles both.
-- * cancelled_at is written in Malaysia time by cancel_appointment.
-- * doctor.doctor_type exists (GENERAL, SPECIALIST).
--
-- Shared-schema changes (additive only, tell the group):
--   feedback.comment_status, medical_history.complaint_category / diagnosis_category,
--   chat_message.intent_source. submit_feedback is replaced (same signature and
--   return type); the old body is kept in reports_rollback.sql.
-- ============================================================================

-- ---------------------------------------------------------------------------
-- 1. Columns
-- ---------------------------------------------------------------------------
alter table public.feedback
  add column if not exists comment_status varchar(10) not null default 'PENDING';
alter table public.medical_history
  add column if not exists complaint_category varchar(30),
  add column if not exists diagnosis_category varchar(40);
alter table public.chat_message
  add column if not exists intent_source varchar(15);

do $$
begin
  if not exists (select 1 from pg_constraint where conname = 'feedback_comment_status_check') then
    alter table public.feedback add constraint feedback_comment_status_check
      check (comment_status in ('PENDING', 'APPROVED', 'HIDDEN'));
  end if;
  if not exists (select 1 from pg_constraint where conname = 'medical_history_complaint_category_check') then
    alter table public.medical_history add constraint medical_history_complaint_category_check
      check (complaint_category is null or complaint_category in (
        'FEVER', 'COUGH_FLU', 'HEADACHE', 'STOMACH', 'CHEST_BREATHING', 'MUSCLE_JOINT',
        'SKIN', 'EYE_EAR', 'URINARY', 'INJURY', 'CHECKUP', 'OTHER'));
  end if;
  if not exists (select 1 from pg_constraint where conname = 'medical_history_diagnosis_category_check') then
    alter table public.medical_history add constraint medical_history_diagnosis_category_check
      check (diagnosis_category is null or diagnosis_category in (
        'URTI', 'PHARYNGITIS_TONSILLITIS', 'ILI', 'BRONCHITIS', 'ALLERGIC_RHINITIS', 'ASTHMA',
        'GASTROENTERITIS', 'GASTRITIS_DYSPEPSIA', 'UTI', 'TENSION_HEADACHE', 'MIGRAINE',
        'HYPERTENSION', 'T2DM', 'MUSCULOSKELETAL', 'DERMATITIS', 'CONJUNCTIVITIS',
        'OTITIS_MEDIA', 'VIRAL_FEVER', 'OTHER'));
  end if;
  if not exists (select 1 from pg_constraint where conname = 'chat_message_intent_source_check') then
    alter table public.chat_message add constraint chat_message_intent_source_check
      check (intent_source is null or intent_source in ('OWN_MODEL', 'AI_API', 'RULE_FALLBACK'));
  end if;
end $$;

-- Report queries join appointments to slots and filter feedback by status.
create index if not exists idx_appointment_slot_id on public.appointment (slot_id);
create index if not exists idx_feedback_comment_status on public.feedback (comment_status, submitted_at desc);

-- ---------------------------------------------------------------------------
-- 2. Helpers (internal: no one may call them directly, see grants at the end)
-- ---------------------------------------------------------------------------

-- "Now" in clinic time. Never use plain now() for clinic dates.
create or replace function public.rpt_now_kl() returns timestamp
language sql stable set search_path = public as $$
  select (now() at time zone 'Asia/Kuala_Lumpur');
$$;

-- A UTC value stored without time zone (default now()) -> Malaysia time.
create or replace function public.rpt_utc_to_kl(p_ts timestamp) returns timestamp
language sql immutable set search_path = public as $$
  select (p_ts at time zone 'UTC') at time zone 'Asia/Kuala_Lumpur';
$$;

-- booked_at in Malaysia time. The patient app functions write Malaysia time and log a
-- BOOKED or RESCHEDULED event; anything else used the UTC default.
create or replace function public.rpt_booked_at_kl(p_appointment_id integer, p_booked_at timestamp)
returns timestamp language sql stable set search_path = public as $$
  select case
    when exists (select 1 from appointment_event_log e
                 where e.appointment_id = p_appointment_id
                   and e.event_type in ('BOOKED', 'RESCHEDULED'))
      then p_booked_at
    else public.rpt_utc_to_kl(p_booked_at)
  end;
$$;

-- Age group on a given day: 0-12, 13-17, 18-39, 40-59, 60+ (UNKNOWN without birth date).
create or replace function public.rpt_age_group(p_dob date, p_on date) returns text
language sql immutable set search_path = public as $$
  select case
    when p_dob is null or p_on is null or p_dob > p_on then 'UNKNOWN'
    when date_part('year', age(p_on, p_dob)) <= 12 then '0-12'
    when date_part('year', age(p_on, p_dob)) <= 17 then '13-17'
    when date_part('year', age(p_on, p_dob)) <= 39 then '18-39'
    when date_part('year', age(p_on, p_dob)) <= 59 then '40-59'
    else '60+'
  end;
$$;

-- MC length bucket for the admin donut.
create or replace function public.rpt_mc_bucket(p_days integer) returns text
language sql immutable set search_path = public as $$
  select case
    when p_days is null or p_days <= 0 then 'NO_MC'
    when p_days <= 2 then '1-2'
    when p_days <= 5 then '3-5'
    when p_days <= 7 then '6-7'
    else '8+'
  end;
$$;

-- Complaint category. The doctor's choice wins; old rows without one are guessed from
-- the text (Malay and English keywords). Callers flag guessed rows as approximate.
create or replace function public.rpt_complaint_category(p_category text, p_text text) returns text
language sql immutable set search_path = public as $$
  select coalesce(nullif(btrim(p_category), ''), case
    when p_text is null or btrim(p_text) = '' then null
    when p_text ~* '(demam|fever|panas badan)' then 'FEVER'
    when p_text ~* '(batuk|cough|selsema|\mflu\M|influenza|sore throat|sakit tekak|hidung|\mnose|pilek)' then 'COUGH_FLU'
    when p_text ~* '(sakit kepala|headache|pening|dizz|migrain)' then 'HEADACHE'
    when p_text ~* '(perut|stomach|abdom|cirit|diarr|muntah|vomit|nause|loya|gastr)' then 'STOMACH'
    when p_text ~* '(dada|chest|sesak|breath|asthma|asma|semput)' then 'CHEST_BREATHING'
    when p_text ~* '(sakit belakang|back pain|sendi|joint|otot|muscle|lenguh)' then 'MUSCLE_JOINT'
    when p_text ~* '(ruam|rash|gatal|itch|kulit|\mskin|eczema)' then 'SKIN'
    when p_text ~* '(\mmata\M|\meye|telinga|\mear\M|\mears\M)' then 'EYE_EAR'
    when p_text ~* '(kencing|urin)' then 'URINARY'
    when p_text ~* '(\mluka\M|injur|jatuh|terseliuh|sprain|wound|\mcut\M)' then 'INJURY'
    when p_text ~* '(check.?up|pemeriksaan|medical exam|saringan|screening)' then 'CHECKUP'
    else 'OTHER'
  end);
$$;

create or replace function public.rpt_diagnosis_category(p_category text, p_text text) returns text
language sql immutable set search_path = public as $$
  select coalesce(nullif(btrim(p_category), ''), case
    when p_text is null or btrim(p_text) = '' then null
    when p_text ~* '(\murti\M|upper resp)' then 'URTI'
    when p_text ~* '(pharyng|tonsil)' then 'PHARYNGITIS_TONSILLITIS'
    when p_text ~* '(influenza|\mili\M|\mflu\M|selsema)' then 'ILI'
    when p_text ~* 'bronch' then 'BRONCHITIS'
    when p_text ~* '(rhinitis|resdung)' then 'ALLERGIC_RHINITIS'
    when p_text ~* '(asthma|\masma\M|lelah)' then 'ASTHMA'
    when p_text ~* '(gastroenter|\mage\M|cirit)' then 'GASTROENTERITIS'
    when p_text ~* '(gastritis|dyspeps|gastrik)' then 'GASTRITIS_DYSPEPSIA'
    when p_text ~* '(\muti\M|urinary tract|jangkitan kencing)' then 'UTI'
    when p_text ~* 'tension' then 'TENSION_HEADACHE'
    when p_text ~* 'migrain' then 'MIGRAINE'
    when p_text ~* '(hypertens|darah tinggi|\mhpt\M)' then 'HYPERTENSION'
    when p_text ~* '(diabet|kencing manis|\mt2dm\M)' then 'T2DM'
    when p_text ~* '(musculoskel|sprain|strain|myalgia)' then 'MUSCULOSKELETAL'
    when p_text ~* '(dermatit|eczema|ekzema)' then 'DERMATITIS'
    when p_text ~* '(conjunctiv|mata merah|pink eye)' then 'CONJUNCTIVITIS'
    when p_text ~* 'otitis' then 'OTITIS_MEDIA'
    when p_text ~* '(fever|demam)' then 'VIRAL_FEVER'
    else 'OTHER'
  end);
$$;

-- Small-group hiding for one breakdown.
-- Input:  [{"key": text, "n": int}, ...] in display order.
-- Output: {"enough": bool, "total_ok": bool, "items": [{"key", "n", "pct", "hidden"}]}
-- * total below p_min_total: enough = false and no items (public screens use 20).
-- * any group under 5: n and pct are null, hidden = true.
-- * exactly one hidden group: the next smallest visible group is hidden too, so the
--   hidden value cannot be worked out from the total.
create or replace function public.rpt_safe(p_items jsonb, p_min_total integer default 20) returns jsonb
language plpgsql immutable set search_path = public as $$
declare
  v_total integer;
  v_hidden integer;
  v_extra text;
  v_out jsonb := '[]'::jsonb;
  r record;
begin
  select coalesce(sum((e ->> 'n')::integer), 0) into v_total
  from jsonb_array_elements(coalesce(p_items, '[]'::jsonb)) e;
  if v_total = 0 or v_total < p_min_total then
    return jsonb_build_object('enough', false, 'items', '[]'::jsonb);
  end if;

  select count(*) into v_hidden
  from jsonb_array_elements(p_items) e where (e ->> 'n')::integer < 5;
  if v_hidden = 1 then
    select e ->> 'key' into v_extra
    from jsonb_array_elements(p_items) e
    where (e ->> 'n')::integer >= 5
    order by (e ->> 'n')::integer, e ->> 'key'
    limit 1;
  end if;

  for r in
    select t.e ->> 'key' as k, (t.e ->> 'n')::integer as n
    from jsonb_array_elements(p_items) with ordinality as t(e, ord)
    order by t.ord
  loop
    if r.n < 5 or r.k = v_extra then
      v_out := v_out || jsonb_build_array(jsonb_build_object('key', r.k, 'n', null, 'pct', null, 'hidden', true));
    else
      v_out := v_out || jsonb_build_array(jsonb_build_object(
        'key', r.k, 'n', r.n, 'pct', round(100.0 * r.n / v_total, 1), 'hidden', false));
    end if;
  end loop;
  return jsonb_build_object('enough', true, 'items', v_out);
end;
$$;

-- Same as rpt_safe but without counts (age and gender show percentages only).
create or replace function public.rpt_safe_pct(p_items jsonb, p_min_total integer default 20) returns jsonb
language sql immutable set search_path = public as $$
  select jsonb_build_object(
    'enough', (s ->> 'enough')::boolean,
    'items', coalesce((select jsonb_agg(i - 'n' order by ord)
                       from jsonb_array_elements(s -> 'items') with ordinality as t(i, ord)), '[]'::jsonb))
  from (select public.rpt_safe(p_items, p_min_total) as s) x;
$$;

-- A single number for public screens: the number, or null when under 5.
create or replace function public.rpt_small(p_n bigint) returns jsonb
language sql immutable set search_path = public as $$
  select case when p_n < 5 then jsonb_build_object('n', null, 'hidden', true)
              else jsonb_build_object('n', p_n, 'hidden', false) end;
$$;

-- Caller must be an ACTIVE user with one of these roles. The database owner (SQL Editor)
-- passes, so the test queries can run there. PostgREST connects as "authenticator",
-- so app and web callers are always checked.
create or replace function public.rpt_require_role(p_roles text[]) returns void
language plpgsql stable security definer set search_path = public as $$
begin
  if session_user in ('postgres', 'supabase_admin') then
    return;
  end if;
  if not exists (
    select 1 from user_account
    where user_id = public.current_user_id()
      and role::text = any (p_roles)
      and account_status = 'ACTIVE'
  ) then
    raise exception '[SC] You do not have access to this.' using hint = 'NOT_ALLOWED';
  end if;
end;
$$;

-- Report date range: p_from and p_to are Malaysia dates, both included.
create or replace function public.rpt_check_range(p_from date, p_to date) returns void
language plpgsql immutable set search_path = public as $$
begin
  if p_from is null or p_to is null or p_from > p_to then
    raise exception '[SC] Please choose a valid date range.' using hint = 'BAD_RANGE';
  end if;
  if p_to - p_from > 731 then
    raise exception '[SC] Please choose a range of two years or less.' using hint = 'BAD_RANGE';
  end if;
end;
$$;

-- ---------------------------------------------------------------------------
-- 3. Feedback (Part A)
-- ---------------------------------------------------------------------------

-- Replaces the module 9 version (same signature): writes feedback directly, keeps the
-- [SC] messages the app already shows, adds the comment length rule and comment_status.
create or replace function public.submit_feedback(p_appointment_id integer, p_rating integer, p_comment text)
returns integer
language plpgsql security definer set search_path = public as $$
declare
  v_booking text;
  v_patient integer;
  v_comment text := nullif(btrim(coalesce(p_comment, '')), '');
  v_id integer;
begin
  if coalesce(public.current_role_name(), '') <> 'PATIENT' then
    raise exception '[SC] Only patients can leave feedback.' using hint = 'NOT_ALLOWED';
  end if;
  if p_rating is null or p_rating < 1 or p_rating > 5 then
    raise exception '[SC] Please choose between 1 and 5 stars.' using hint = 'INVALID_RATING';
  end if;
  if char_length(v_comment) > 500 then
    raise exception '[SC] Please keep your comment to 500 characters or fewer.' using hint = 'COMMENT_TOO_LONG';
  end if;

  select a.booking_status::text, a.patient_id into v_booking, v_patient
  from appointment a
  join patient p on p.patient_id = a.patient_id
  where a.appointment_id = p_appointment_id
    and p.user_id = public.current_user_id()
  for update of a;

  if v_booking is null then
    raise exception '[SC] You can only rate your own visits.' using hint = 'NOT_ALLOWED';
  end if;
  if v_booking <> 'COMPLETED' then
    raise exception '[SC] You can rate a visit after it has been completed.' using hint = 'NOT_COMPLETED';
  end if;

  insert into feedback (appointment_id, patient_id, rating, comment, comment_status)
  values (p_appointment_id, v_patient, p_rating, v_comment, 'PENDING')
  on conflict (appointment_id) do nothing
  returning feedback_id into v_id;

  if v_id is null then
    raise exception '[SC] You have already rated this visit.' using hint = 'ALREADY_REVIEWED';
  end if;
  return v_id;
end;
$$;

-- Staff and admin approve or hide a comment. Only APPROVED comments are ever public.
create or replace function public.set_feedback_comment_status(p_feedback_id integer, p_status text)
returns void
language plpgsql security definer set search_path = public as $$
begin
  perform public.rpt_require_role(array['STAFF', 'ADMIN']);
  if p_status is null or p_status not in ('PENDING', 'APPROVED', 'HIDDEN') then
    raise exception '[SC] Unknown comment status.' using hint = 'BAD_STATUS';
  end if;
  update feedback set comment_status = p_status where feedback_id = p_feedback_id;
  if not found then
    raise exception '[SC] This review no longer exists.' using hint = 'NOT_FOUND';
  end if;
end;
$$;

-- PUBLIC (anon). Rating summary and the latest approved comments, never a name or id.
create or replace function public.get_feedback_summary() returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_count integer;
  v_avg numeric;
  v_stars jsonb;
  v_comments jsonb;
begin
  select count(*), avg(rating) into v_count, v_avg from feedback;
  if v_count < 5 then
    return jsonb_build_object('enough', false);
  end if;

  select jsonb_agg(jsonb_build_object('key', s::text, 'n',
           (select count(*) from feedback f where f.rating = s)) order by s desc)
  into v_stars
  from generate_series(5, 1, -1) s;

  select coalesce(jsonb_agg(jsonb_build_object('rating', rating, 'comment', comment, 'month', month)
                            order by submitted_at desc, feedback_id desc), '[]'::jsonb)
  into v_comments
  from (
    select rating, btrim(comment) as comment, submitted_at, feedback_id,
           to_char(public.rpt_utc_to_kl(submitted_at), 'FMMonth YYYY') as month
    from feedback
    where comment_status = 'APPROVED'
      and comment is not null
      and coalesce(array_length(regexp_split_to_array(btrim(comment), '\s+'), 1), 0) >= 3
    order by submitted_at desc, feedback_id desc
    limit 10
  ) c;

  return jsonb_build_object(
    'enough', true,
    'average', round(v_avg, 1),
    'review_count', v_count,
    'stars', public.rpt_safe(v_stars, 20),
    'comments', v_comments);
end;
$$;

-- ---------------------------------------------------------------------------
-- 4. Consultation save (Part D)
-- ---------------------------------------------------------------------------
create or replace function public.save_consultation(
  p_appointment_id integer,
  p_complaint text,
  p_complaint_category text,
  p_diagnosis text,
  p_diagnosis_category text,
  p_notes text,
  p_mc_days integer
) returns jsonb
language plpgsql security definer set search_path = public as $$
declare
  v_doctor integer;
  v_slot_doctor integer;
  v_patient integer;
  v_status text;
  v_attendance text;
  v_today date := public.rpt_now_kl()::date;
  v_days integer := coalesce(p_mc_days, 0);
  v_history integer;
  v_mc integer;
begin
  select d.doctor_id into v_doctor
  from doctor d join user_account u on u.user_id = d.user_id
  where u.user_id = public.current_user_id()
    and u.role = 'DOCTOR' and u.account_status = 'ACTIVE' and d.is_active;
  if v_doctor is null then
    raise exception '[SC] Only doctors can record a consultation.' using hint = 'NOT_ALLOWED';
  end if;

  select a.patient_id, a.booking_status::text, s.doctor_id
  into v_patient, v_status, v_slot_doctor
  from appointment a join appointment_slot s on s.slot_id = a.slot_id
  where a.appointment_id = p_appointment_id
  for update of a;
  if v_patient is null or v_slot_doctor is distinct from v_doctor then
    raise exception '[SC] This appointment is not assigned to you.' using hint = 'NOT_ALLOWED';
  end if;
  if v_status not in ('BOOKED', 'CONFIRMED', 'COMPLETED') then
    raise exception '[SC] This appointment cannot be recorded because its status is %.',
      replace(lower(v_status), '_', ' ') using hint = 'BAD_STATUS';
  end if;
  if v_status <> 'COMPLETED' then
    select attendance_status::text into v_attendance
    from attendance_record where appointment_id = p_appointment_id;
    if v_attendance is distinct from 'CHECKED_IN' then
      raise exception '[SC] The patient must be checked in first.' using hint = 'NOT_CHECKED_IN';
    end if;
  end if;
  if exists (select 1 from medical_history where appointment_id = p_appointment_id) then
    raise exception '[SC] This consultation is already recorded.' using hint = 'ALREADY_RECORDED';
  end if;

  if nullif(btrim(coalesce(p_complaint, '')), '') is null
     or nullif(btrim(coalesce(p_diagnosis, '')), '') is null then
    raise exception '[SC] Chief complaint and diagnosis are required.' using hint = 'REQUIRED';
  end if;
  if char_length(btrim(p_complaint)) > 255 or char_length(btrim(p_diagnosis)) > 255 then
    raise exception '[SC] Complaint and diagnosis must be 255 characters or fewer.' using hint = 'TOO_LONG';
  end if;
  if v_days < 0 or v_days > 30 then
    raise exception '[SC] An MC longer than 30 days needs the clinic manager.' using hint = 'MC_TOO_LONG';
  end if;

  if nullif(btrim(p_complaint_category), '') is not null and btrim(p_complaint_category) <> all (array[
       'FEVER', 'COUGH_FLU', 'HEADACHE', 'STOMACH', 'CHEST_BREATHING', 'MUSCLE_JOINT',
       'SKIN', 'EYE_EAR', 'URINARY', 'INJURY', 'CHECKUP', 'OTHER']) then
    raise exception '[SC] Unknown complaint category.' using hint = 'BAD_CATEGORY';
  end if;
  if nullif(btrim(p_diagnosis_category), '') is not null and btrim(p_diagnosis_category) <> all (array[
       'URTI', 'PHARYNGITIS_TONSILLITIS', 'ILI', 'BRONCHITIS', 'ALLERGIC_RHINITIS', 'ASTHMA',
       'GASTROENTERITIS', 'GASTRITIS_DYSPEPSIA', 'UTI', 'TENSION_HEADACHE', 'MIGRAINE',
       'HYPERTENSION', 'T2DM', 'MUSCULOSKELETAL', 'DERMATITIS', 'CONJUNCTIVITIS',
       'OTITIS_MEDIA', 'VIRAL_FEVER', 'OTHER']) then
    raise exception '[SC] Unknown diagnosis category.' using hint = 'BAD_CATEGORY';
  end if;

  -- No category (older app version) is stored as OTHER.
  insert into medical_history (patient_id, appointment_id, doctor_id, chief_complaint,
                               complaint_category, diagnosis, diagnosis_category, notes)
  values (v_patient, p_appointment_id, v_doctor, btrim(p_complaint),
          coalesce(nullif(btrim(p_complaint_category), ''), 'OTHER'), btrim(p_diagnosis),
          coalesce(nullif(btrim(p_diagnosis_category), ''), 'OTHER'), nullif(btrim(coalesce(p_notes, '')), ''))
  returning history_id into v_history;

  -- An MC issued earlier through issue_medical_certificate is kept as it is.
  if v_days > 0 then
    insert into medical_certificate (appointment_id, patient_id, doctor_id, start_date, end_date, issued_at)
    values (p_appointment_id, v_patient, v_doctor, v_today, v_today + (v_days - 1), now() at time zone 'UTC')
    on conflict (appointment_id) do nothing
    returning mc_id into v_mc;
  end if;

  return jsonb_build_object('history_id', v_history, 'mc_id', v_mc,
                            'mc_already_existed', v_days > 0 and v_mc is null);
end;
$$;

-- ---------------------------------------------------------------------------
-- 5. PUBLIC clinic insights (Part B). Presets only, aggregates only, no diagnosis.
-- ---------------------------------------------------------------------------
create or replace function public.get_public_clinic_stats(p_period text) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_now timestamp := public.rpt_now_kl();
  v_month timestamp := date_trunc('month', public.rpt_now_kl());
  v_from timestamp;
  v_clinic jsonb;
  v_doctors jsonb;
  v_visits jsonb;
  v_complaints jsonb;
  v_approx boolean;
  v_age jsonb;
  v_gender jsonb;
  v_rating jsonb;
  v_days jsonb;
  v_hours jsonb;
  v_n integer;
  v_avg numeric;
begin
  v_from := case p_period
    when 'MONTH' then v_month
    when '3_MONTHS' then v_month - interval '2 months'
    when 'YEAR' then date_trunc('year', v_now)
  end;
  if v_from is null then
    raise exception '[SC] Unknown period.' using hint = 'BAD_PERIOD';
  end if;

  select jsonb_build_object('name', clinic_name, 'address', address, 'phone', phone_number)
  into v_clinic
  from clinic_setting where is_active order by setting_id limit 1;

  select jsonb_build_object(
    'general', count(*) filter (where doctor_type = 'GENERAL'),
    'specialist', count(*) filter (where doctor_type = 'SPECIALIST'))
  into v_doctors
  from doctor where is_active;

  -- Completed visits this calendar month and last month (independent of the period).
  select jsonb_build_object(
    'this_month', public.rpt_small(count(*) filter (where s.slot_start >= v_month)),
    'last_month', public.rpt_small(count(*) filter (where s.slot_start < v_month)))
  into v_visits
  from appointment a join appointment_slot s on s.slot_id = a.slot_id
  where a.booking_status = 'COMPLETED'
    and s.slot_start >= v_month - interval '1 month' and s.slot_start <= v_now;

  -- Completed visits in each calendar month of the period, oldest first ("This year" is
  -- January to this month), and the period total. A month with 1-4 visits is hidden; a
  -- month with none is 0, which says nothing about anyone.
  v_visits := v_visits || jsonb_build_object(
    'by_month', (
      select coalesce(jsonb_agg(jsonb_build_object('month', to_char(m, 'YYYY-MM')) ||
               case when n = 0 then jsonb_build_object('n', 0, 'hidden', false) else public.rpt_small(n) end
               order by m), '[]'::jsonb)
      from (
        select g.m, (select count(*)
                     from appointment a join appointment_slot s on s.slot_id = a.slot_id
                     where a.booking_status = 'COMPLETED'
                       and s.slot_start >= g.m and s.slot_start < g.m + interval '1 month'
                       and s.slot_start <= v_now) as n
        from generate_series(date_trunc('month', v_from), v_month, interval '1 month') as g(m)
      ) x),
    'period_total', (
      select public.rpt_small(count(*))
      from appointment a join appointment_slot s on s.slot_id = a.slot_id
      where a.booking_status = 'COMPLETED' and s.slot_start >= v_from and s.slot_start <= v_now));

  -- Reasons for visit (complaint categories), ranked. "Others" is one group, its text never leaves.
  select coalesce(jsonb_agg(jsonb_build_object('key', cat, 'n', n) order by n desc, cat), '[]'::jsonb),
         coalesce(bool_or(approx), false)
  into v_complaints, v_approx
  from (
    select public.rpt_complaint_category(mh.complaint_category, mh.chief_complaint) as cat,
           count(*) as n, bool_or(mh.complaint_category is null) as approx
    from medical_history mh
    join appointment a on a.appointment_id = mh.appointment_id
    join appointment_slot s on s.slot_id = a.slot_id
    where s.slot_start >= v_from and s.slot_start <= v_now
    group by 1
  ) c
  where cat is not null;

  -- Age groups and gender of patients seen in the period (percentages only).
  with seen as (
    select distinct p.patient_id, p.date_of_birth, p.gender
    from appointment a
    join appointment_slot s on s.slot_id = a.slot_id
    join patient p on p.patient_id = a.patient_id
    where a.booking_status = 'COMPLETED' and s.slot_start >= v_from and s.slot_start <= v_now
  )
  select
    (select jsonb_agg(jsonb_build_object('key', g, 'n',
              (select count(*) from seen where public.rpt_age_group(date_of_birth, v_now::date) = g)) order by o)
     from unnest(array['0-12', '13-17', '18-39', '40-59', '60+', 'UNKNOWN']) with ordinality as t(g, o)),
    (select jsonb_agg(jsonb_build_object('key', g, 'n',
              (select count(*) from seen where coalesce(gender::text, 'NOT_STATED') = g)) order by o)
     from unnest(array['FEMALE', 'MALE', 'OTHER', 'NOT_STATED']) with ordinality as t(g, o))
  into v_age, v_gender;
  -- Buckets nobody falls in are left out, so an empty "UNKNOWN" is not shown as "<5".
  v_age := (select coalesce(jsonb_agg(e), '[]'::jsonb) from jsonb_array_elements(v_age) e
            where (e ->> 'n')::integer > 0 or e ->> 'key' <> 'UNKNOWN');
  v_gender := (select coalesce(jsonb_agg(e), '[]'::jsonb) from jsonb_array_elements(v_gender) e
               where (e ->> 'n')::integer > 0 or e ->> 'key' in ('FEMALE', 'MALE'));

  -- Rating for reviews given in the period.
  select count(*), avg(rating) into v_n, v_avg
  from feedback
  where public.rpt_utc_to_kl(submitted_at) >= v_from and public.rpt_utc_to_kl(submitted_at) <= v_now;
  v_rating := case when v_n < 5 then jsonb_build_object('enough', false)
                   else jsonb_build_object('enough', true, 'average', round(v_avg, 1), 'review_count', v_n) end;

  -- Busiest weekdays and hours: appointments that took place or were due (not cancelled),
  -- over the weekdays and hours the clinic had slots.
  with slots as (
    select s.slot_id, s.slot_start from appointment_slot s
    where s.slot_start >= v_from and s.slot_start <= v_now
  ), used as (
    select sl.slot_start from appointment a join slots sl on sl.slot_id = a.slot_id
    where a.booking_status in ('BOOKED', 'CONFIRMED', 'COMPLETED', 'NO_SHOW')
  )
  select
    (select coalesce(jsonb_agg(jsonb_build_object('key', d, 'n',
              (select count(*) from used where extract(isodow from slot_start) = d)) order by d), '[]'::jsonb)
     from (select distinct extract(isodow from slot_start)::integer as d from slots) x),
    (select coalesce(jsonb_agg(jsonb_build_object('key', h, 'n',
              (select count(*) from used where extract(hour from slot_start) = h)) order by h), '[]'::jsonb)
     from (select distinct extract(hour from slot_start)::integer as h from slots) y)
  into v_days, v_hours;

  return jsonb_build_object(
    'period', p_period,
    'from', to_char(v_from, 'YYYY-MM-DD'),
    'to', to_char(v_now, 'YYYY-MM-DD'),
    'clinic', coalesce(v_clinic, '{}'::jsonb),
    'doctors', v_doctors,
    'visits', v_visits,
    'complaints', public.rpt_safe(v_complaints, 20) || jsonb_build_object('approximate', v_approx),
    'age_groups', public.rpt_safe_pct(v_age, 20),
    'gender', public.rpt_safe_pct(v_gender, 20),
    'rating', v_rating,
    'busiest_days', public.rpt_safe(v_days, 20),
    'busiest_hours', public.rpt_safe(v_hours, 20));
end;
$$;

-- ---------------------------------------------------------------------------
-- 6. ADMIN report functions (one per card group). p_from / p_to are Malaysia
--    dates, both included. Every one checks role = ADMIN and ACTIVE first.
-- ---------------------------------------------------------------------------

-- Card 2: appointments.
create or replace function public.rpt_appointments(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_start timestamp := p_from::timestamp;
  v_end timestamp := (p_to + 1)::timestamp;
  v_prev_start timestamp := (p_from - (p_to - p_from + 1))::timestamp;
  v_now timestamp := public.rpt_now_kl();
  v_cur jsonb;
  v_prev jsonb;
  v_split jsonb;
  v_weekly jsonb;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  select jsonb_build_object(
    'total', count(*),
    'completed', count(*) filter (where a.booking_status = 'COMPLETED'),
    'cancelled', count(*) filter (where a.booking_status = 'CANCELLED'),
    'rescheduled', count(*) filter (where a.booking_status = 'RESCHEDULED'),
    'no_show', count(*) filter (where a.booking_status = 'NO_SHOW'),
    'upcoming', count(*) filter (where a.booking_status in ('BOOKED', 'CONFIRMED') and s.slot_start > v_now),
    'open_past', count(*) filter (where a.booking_status in ('BOOKED', 'CONFIRMED') and s.slot_start <= v_now))
  into v_cur
  from appointment a join appointment_slot s on s.slot_id = a.slot_id
  where s.slot_start >= v_start and s.slot_start < v_end;

  select jsonb_build_object(
    'total', count(*),
    'completed', count(*) filter (where a.booking_status = 'COMPLETED'),
    'cancelled', count(*) filter (where a.booking_status = 'CANCELLED'),
    'no_show', count(*) filter (where a.booking_status = 'NO_SHOW'))
  into v_prev
  from appointment a join appointment_slot s on s.slot_id = a.slot_id
  where s.slot_start >= v_prev_start and s.slot_start < v_start;

  select coalesce(jsonb_agg(jsonb_build_object('key', st, 'n', n) order by n desc), '[]'::jsonb)
  into v_split
  from (select a.booking_status::text as st, count(*) as n
        from appointment a join appointment_slot s on s.slot_id = a.slot_id
        where s.slot_start >= v_start and s.slot_start < v_end
        group by 1) x;

  select coalesce(jsonb_agg(jsonb_build_object('week', wk, 'total', total, 'completed', completed,
                                               'cancelled', cancelled, 'no_show', no_show) order by wk), '[]'::jsonb)
  into v_weekly
  from (select to_char(date_trunc('week', s.slot_start), 'YYYY-MM-DD') as wk,
               count(*) as total,
               count(*) filter (where a.booking_status = 'COMPLETED') as completed,
               count(*) filter (where a.booking_status = 'CANCELLED') as cancelled,
               count(*) filter (where a.booking_status = 'NO_SHOW') as no_show
        from appointment a join appointment_slot s on s.slot_id = a.slot_id
        where s.slot_start >= v_start and s.slot_start < v_end
        group by 1) w;

  return jsonb_build_object('current', v_cur, 'previous', v_prev, 'status_split', v_split, 'weekly', v_weekly);
end;
$$;

-- Card 3: rates, for this range and the same length just before it.
create or replace function public.rpt_rates_window(p_start timestamp, p_end timestamp, p_cutoff integer)
returns jsonb language sql stable set search_path = public as $$
  select jsonb_build_object(
    'total', count(*),
    'completed', count(*) filter (where a.booking_status = 'COMPLETED'),
    'no_show', count(*) filter (where a.booking_status = 'NO_SHOW'),
    'cancelled', count(*) filter (where a.booking_status = 'CANCELLED'),
    'late_cancelled', count(*) filter (where a.booking_status = 'CANCELLED' and a.cancelled_at is not null
                                         and a.cancelled_at > s.slot_start - make_interval(hours => p_cutoff)),
    'avg_lead_hours', round((avg(extract(epoch from s.slot_start - public.rpt_booked_at_kl(a.appointment_id, a.booked_at)))
                             filter (where a.booking_status <> 'RESCHEDULED') / 3600.0)::numeric, 1))
  from appointment a join appointment_slot s on s.slot_id = a.slot_id
  where s.slot_start >= p_start and s.slot_start < p_end;
$$;

create or replace function public.rpt_rates(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_cutoff integer;
  v_days integer := p_to - p_from + 1;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);
  select cancel_cutoff_hours into v_cutoff from clinic_setting where is_active order by setting_id limit 1;
  v_cutoff := coalesce(v_cutoff, 24);
  return jsonb_build_object(
    'cutoff_hours', v_cutoff,
    'current', public.rpt_rates_window(p_from::timestamp, (p_to + 1)::timestamp, v_cutoff),
    'previous', public.rpt_rates_window((p_from - v_days)::timestamp, p_from::timestamp, v_cutoff));
end;
$$;

-- Card 4: demand heatmap and slot utilisation.
create or replace function public.rpt_demand(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_start timestamp := p_from::timestamp;
  v_end timestamp := (p_to + 1)::timestamp;
  v_heat jsonb;
  v_offered bigint;
  v_booked bigint;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  select coalesce(jsonb_agg(jsonb_build_object('dow', dow, 'hour', hr, 'n', n) order by dow, hr), '[]'::jsonb)
  into v_heat
  from (select extract(isodow from s.slot_start)::integer as dow, extract(hour from s.slot_start)::integer as hr,
               count(*) as n
        from appointment a join appointment_slot s on s.slot_id = a.slot_id
        where s.slot_start >= v_start and s.slot_start < v_end
          and a.booking_status in ('BOOKED', 'CONFIRMED', 'COMPLETED', 'NO_SHOW')
        group by 1, 2) h;

  select coalesce(sum(capacity), 0) into v_offered
  from appointment_slot where slot_start >= v_start and slot_start < v_end;
  select count(*) into v_booked
  from appointment a join appointment_slot s on s.slot_id = a.slot_id
  where s.slot_start >= v_start and s.slot_start < v_end
    and a.booking_status in ('BOOKED', 'CONFIRMED', 'COMPLETED', 'NO_SHOW');

  return jsonb_build_object('heatmap', v_heat, 'places_offered', v_offered, 'places_booked', v_booked,
    'utilisation_pct', case when v_offered = 0 then null else round(100.0 * v_booked / v_offered, 1) end);
end;
$$;

-- Card 5: doctors (per-doctor numbers are allowed for the admin, never patient names).
create or replace function public.rpt_doctors(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_rows jsonb;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  select coalesce(jsonb_agg(jsonb_build_object(
           'doctor', full_name, 'type', doctor_type, 'specialization', specialization, 'active', is_active,
           'appointments', total, 'completed', completed, 'no_show', no_show, 'cancelled', cancelled,
           'reviews', reviews, 'rating', case when reviews >= 5 then rating end) order by total desc, full_name), '[]'::jsonb)
  into v_rows
  from (
    select d.doctor_id, d.full_name, d.doctor_type, d.specialization, d.is_active,
           count(a.appointment_id) as total,
           count(*) filter (where a.booking_status = 'COMPLETED') as completed,
           count(*) filter (where a.booking_status = 'NO_SHOW') as no_show,
           count(*) filter (where a.booking_status = 'CANCELLED') as cancelled,
           count(f.feedback_id) as reviews,
           round(avg(f.rating), 1) as rating
    from doctor d
    left join appointment_slot s on s.doctor_id = d.doctor_id
                                and s.slot_start >= p_from::timestamp and s.slot_start < (p_to + 1)::timestamp
    left join appointment a on a.slot_id = s.slot_id
    left join feedback f on f.appointment_id = a.appointment_id
    group by d.doctor_id, d.full_name, d.doctor_type, d.specialization, d.is_active
  ) x;
  return jsonb_build_object('doctors', v_rows);
end;
$$;

-- Card 6: patients. Sign-ups by week, new versus returning among patients seen.
create or replace function public.rpt_patients(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_signups jsonb;
  v_new bigint;
  v_returning bigint;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  select coalesce(jsonb_agg(jsonb_build_object('week', wk, 'n', n) order by wk), '[]'::jsonb)
  into v_signups
  from (select to_char(date_trunc('week', public.rpt_utc_to_kl(created_at)), 'YYYY-MM-DD') as wk, count(*) as n
        from user_account
        where role = 'PATIENT'
          and public.rpt_utc_to_kl(created_at) >= p_from::timestamp
          and public.rpt_utc_to_kl(created_at) < (p_to + 1)::timestamp
        group by 1) w;

  -- New = the patient's first completed visit ever falls in the range.
  with firsts as (
    select a.patient_id, min(s.slot_start) as first_visit
    from appointment a join appointment_slot s on s.slot_id = a.slot_id
    where a.booking_status = 'COMPLETED'
    group by a.patient_id
  ), seen as (
    select distinct a.patient_id
    from appointment a join appointment_slot s on s.slot_id = a.slot_id
    where a.booking_status = 'COMPLETED'
      and s.slot_start >= p_from::timestamp and s.slot_start < (p_to + 1)::timestamp
  )
  select count(*) filter (where f.first_visit >= p_from::timestamp),
         count(*) filter (where f.first_visit < p_from::timestamp)
  into v_new, v_returning
  from seen join firsts f using (patient_id);

  return jsonb_build_object('signups_weekly', v_signups,
    'new_vs_returning', jsonb_build_array(jsonb_build_object('key', 'NEW', 'n', v_new),
                                          jsonb_build_object('key', 'RETURNING', 'n', v_returning)));
end;
$$;

-- Card 7: age and gender of patients seen, percentages only, groups under 5 hidden.
create or replace function public.rpt_demographics(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_age jsonb;
  v_gender jsonb;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  with seen as (
    select distinct p.patient_id, p.date_of_birth, p.gender
    from appointment a
    join appointment_slot s on s.slot_id = a.slot_id
    join patient p on p.patient_id = a.patient_id
    where a.booking_status = 'COMPLETED'
      and s.slot_start >= p_from::timestamp and s.slot_start < (p_to + 1)::timestamp
  )
  select
    (select jsonb_agg(jsonb_build_object('key', g, 'n',
              (select count(*) from seen where public.rpt_age_group(date_of_birth, p_to) = g)) order by o)
     from unnest(array['0-12', '13-17', '18-39', '40-59', '60+', 'UNKNOWN']) with ordinality as t(g, o)),
    (select jsonb_agg(jsonb_build_object('key', g, 'n',
              (select count(*) from seen where coalesce(gender::text, 'NOT_STATED') = g)) order by o)
     from unnest(array['FEMALE', 'MALE', 'OTHER', 'NOT_STATED']) with ordinality as t(g, o))
  into v_age, v_gender;

  v_age := (select coalesce(jsonb_agg(e), '[]'::jsonb) from jsonb_array_elements(v_age) e
            where (e ->> 'n')::integer > 0 or e ->> 'key' <> 'UNKNOWN');
  v_gender := (select coalesce(jsonb_agg(e), '[]'::jsonb) from jsonb_array_elements(v_gender) e
               where (e ->> 'n')::integer > 0 or e ->> 'key' in ('FEMALE', 'MALE'));

  return jsonb_build_object('age_groups', public.rpt_safe_pct(v_age, 20),
                            'gender', public.rpt_safe_pct(v_gender, 20));
end;
$$;

-- Card 8: complaint categories by month (aggregate). approx = rows guessed from text.
create or replace function public.rpt_health_trends(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_rows jsonb;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  select coalesce(jsonb_agg(jsonb_build_object('month', mon, 'category', cat, 'n', n, 'approx', approx)
                            order by mon, n desc, cat), '[]'::jsonb)
  into v_rows
  from (select to_char(date_trunc('month', s.slot_start), 'YYYY-MM') as mon,
               public.rpt_complaint_category(mh.complaint_category, mh.chief_complaint) as cat,
               count(*) as n,
               count(*) filter (where mh.complaint_category is null) as approx
        from medical_history mh
        join appointment a on a.appointment_id = mh.appointment_id
        join appointment_slot s on s.slot_id = a.slot_id
        where s.slot_start >= p_from::timestamp and s.slot_start < (p_to + 1)::timestamp
        group by 1, 2) x
  where cat is not null;
  return jsonb_build_object('rows', v_rows);
end;
$$;

-- Card 9: diagnosis analysis. Counts under 5 come back as null with hidden = true.
-- The month before p_from is included so "change from last month" works for the first month.
create or replace function public.rpt_diagnosis(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_first timestamp := date_trunc('month', p_from::timestamp) - interval '1 month';
  v_first_in text := to_char(date_trunc('month', p_from::timestamp), 'YYYY-MM');
  v_last_month text := to_char(date_trunc('month', p_to::timestamp), 'YYYY-MM');
  v_base jsonb;
  v_monthly jsonb;
  v_top jsonb;
  v_share jsonb;
  v_ages jsonb;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  -- One row per consultation: month, diagnosis group, guessed or not, age group.
  select coalesce(jsonb_agg(jsonb_build_object(
           'mon', to_char(date_trunc('month', s.slot_start), 'YYYY-MM'),
           'diag', public.rpt_diagnosis_category(mh.diagnosis_category, mh.diagnosis),
           'approx', mh.diagnosis_category is null,
           'age_group', public.rpt_age_group(p.date_of_birth, s.slot_start::date))), '[]'::jsonb)
  into v_base
  from medical_history mh
  join appointment a on a.appointment_id = mh.appointment_id
  join appointment_slot s on s.slot_id = a.slot_id
  join patient p on p.patient_id = mh.patient_id
  where s.slot_start >= v_first and s.slot_start < (p_to + 1)::timestamp
    and public.rpt_diagnosis_category(mh.diagnosis_category, mh.diagnosis) is not null;

  -- Monthly table: count, guessed or not, most affected age group (only when that group has 5+).
  with dx as (
    select * from jsonb_to_recordset(v_base) as d(mon text, diag text, approx boolean, age_group text)
  ), by_age as (
    select mon, diag, age_group, count(*) as n,
           row_number() over (partition by mon, diag order by count(*) desc, age_group) as rk
    from dx group by mon, diag, age_group
  ), m as (
    select mon, diag, count(*) as n, bool_or(approx) as approx from dx group by mon, diag
  )
  select coalesce(jsonb_agg(jsonb_build_object(
           'month', m.mon, 'diagnosis', m.diag,
           'n', case when m.n >= 5 then m.n end, 'hidden', m.n < 5, 'approx', m.approx,
           'in_range', m.mon >= v_first_in,
           'top_age_group', case when b.n >= 5 then b.age_group end) order by m.mon, m.n desc, m.diag), '[]'::jsonb)
  into v_monthly
  from m left join by_age b on b.mon = m.mon and b.diag = m.diag and b.rk = 1;

  -- Top 3 illnesses in the range. OTHER is a mixed group, so it is not ranked.
  select coalesce(jsonb_agg(diag order by n desc, diag), '[]'::jsonb) into v_top
  from (select diag, count(*) as n
        from jsonb_to_recordset(v_base) as d(mon text, diag text)
        where mon >= v_first_in and diag <> 'OTHER'
        group by diag order by n desc, diag limit 3) t;

  -- Share by illness in the last month of the range.
  select coalesce(jsonb_agg(jsonb_build_object('key', diag, 'n', n) order by n desc, diag), '[]'::jsonb)
  into v_share
  from (select diag, count(*) as n
        from jsonb_to_recordset(v_base) as d(mon text, diag text)
        where mon = v_last_month group by diag) s;

  -- Age groups for the top illnesses (stacked bar).
  select coalesce(jsonb_agg(jsonb_build_object('diagnosis', t.diag, 'groups', public.rpt_safe(
           (select jsonb_agg(jsonb_build_object('key', g, 'n',
                     (select count(*) from jsonb_to_recordset(v_base) as d(mon text, diag text, age_group text)
                      where d.diag = t.diag and d.age_group = g and d.mon >= v_first_in)) order by o)
            from unnest(array['0-12', '13-17', '18-39', '40-59', '60+']) with ordinality as u(g, o)), 0))
         order by t.ord), '[]'::jsonb)
  into v_ages
  from jsonb_array_elements_text(v_top) with ordinality as t(diag, ord);

  return jsonb_build_object('monthly', v_monthly, 'top', v_top, 'last_month', v_last_month,
                            'share', public.rpt_safe(v_share, 0), 'top_age_groups', v_ages);
end;
$$;

-- Card 9a: medical certificates.
create or replace function public.rpt_mc(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_base jsonb;
  v_visits bigint;
  v_mcs bigint;
  v_avg numeric;
  v_long bigint;
  v_buckets jsonb;
  v_by_dx jsonb;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  -- One row per completed visit: MC days (0 = no MC) and diagnosis group (null if not recorded).
  select coalesce(jsonb_agg(jsonb_build_object(
           'days', case when mc.mc_id is null then 0 else (mc.end_date - mc.start_date + 1) end,
           'diag', public.rpt_diagnosis_category(mh.diagnosis_category, mh.diagnosis))), '[]'::jsonb)
  into v_base
  from appointment a
  join appointment_slot s on s.slot_id = a.slot_id
  left join medical_certificate mc on mc.appointment_id = a.appointment_id
  left join medical_history mh on mh.appointment_id = a.appointment_id
  where a.booking_status = 'COMPLETED'
    and s.slot_start >= p_from::timestamp and s.slot_start < (p_to + 1)::timestamp;

  select count(*), count(*) filter (where days > 0), round(avg(days) filter (where days > 0), 1),
         count(*) filter (where days > 7)
  into v_visits, v_mcs, v_avg, v_long
  from jsonb_to_recordset(v_base) as d(days integer);

  select jsonb_agg(jsonb_build_object('key', b, 'n',
           (select count(*) from jsonb_to_recordset(v_base) as d(days integer)
            where public.rpt_mc_bucket(d.days) = b)) order by o)
  into v_buckets
  from unnest(array['NO_MC', '1-2', '3-5', '6-7', '8+']) with ordinality as t(b, o);

  select coalesce(jsonb_agg(jsonb_build_object('diagnosis', diag,
           'mcs', case when n >= 5 then n end, 'avg_days', case when n >= 5 then avg_days end,
           'longer_than_7', case when n >= 5 then long_n end,
           'hidden', n < 5) order by n desc, diag), '[]'::jsonb)
  into v_by_dx
  from (select diag, count(*) as n, round(avg(days), 1) as avg_days, count(*) filter (where days > 7) as long_n
        from jsonb_to_recordset(v_base) as d(days integer, diag text)
        where days > 0 and diag is not null group by diag) x;

  return jsonb_build_object('completed_visits', v_visits, 'with_mc', v_mcs,
    'share_pct', case when v_visits = 0 then null else round(100.0 * v_mcs / v_visits, 1) end,
    'avg_days', v_avg, 'longer_than_7', v_long,
    'lengths', public.rpt_safe(v_buckets, 0), 'by_diagnosis', v_by_dx);
end;
$$;

-- Card 10: feedback. Average by month (hidden under 5 reviews), stars, and every
-- comment waiting for a check (comment text and rating only, never the patient).
create or replace function public.rpt_feedback(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_monthly jsonb;
  v_stars jsonb;
  v_counts jsonb;
  v_pending jsonb;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  select coalesce(jsonb_agg(jsonb_build_object('month', mon, 'reviews', n,
           'average', case when n >= 5 then avg_rating end) order by mon), '[]'::jsonb)
  into v_monthly
  from (select to_char(date_trunc('month', public.rpt_utc_to_kl(submitted_at)), 'YYYY-MM') as mon,
               count(*) as n, round(avg(rating), 1) as avg_rating
        from feedback
        where public.rpt_utc_to_kl(submitted_at) >= p_from::timestamp
          and public.rpt_utc_to_kl(submitted_at) < (p_to + 1)::timestamp
        group by 1) m;

  select jsonb_agg(jsonb_build_object('key', s::text, 'n',
           (select count(*) from feedback f where f.rating = s
              and public.rpt_utc_to_kl(f.submitted_at) >= p_from::timestamp
              and public.rpt_utc_to_kl(f.submitted_at) < (p_to + 1)::timestamp)) order by s desc)
  into v_stars
  from generate_series(5, 1, -1) s;

  select jsonb_build_object(
    'pending', count(*) filter (where comment_status = 'PENDING' and comment is not null),
    'approved', count(*) filter (where comment_status = 'APPROVED' and comment is not null),
    'hidden', count(*) filter (where comment_status = 'HIDDEN' and comment is not null))
  into v_counts from feedback;

  select coalesce(jsonb_agg(jsonb_build_object('id', feedback_id, 'rating', rating, 'comment', comment,
           'date', to_char(public.rpt_utc_to_kl(submitted_at), 'YYYY-MM-DD')) order by submitted_at desc), '[]'::jsonb)
  into v_pending
  from (select feedback_id, rating, comment, submitted_at from feedback
        where comment_status = 'PENDING' and comment is not null
        order by submitted_at desc limit 50) p;

  return jsonb_build_object('monthly', v_monthly, 'stars', v_stars, 'comment_counts', v_counts,
                            'pending_comments', v_pending);
end;
$$;

-- Card 11: follow-up.
create or replace function public.rpt_follow_up(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v jsonb;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  select jsonb_build_object(
    'created', count(*),
    'completed', count(*) filter (where status = 'COMPLETED'),
    'unsuccessful', count(*) filter (where status = 'UNSUCCESSFUL'),
    'completion_pct', case when count(*) = 0 then null
                           else round(100.0 * count(*) filter (where status = 'COMPLETED') / count(*), 1) end,
    'status_split', jsonb_build_array(
      jsonb_build_object('key', 'PENDING', 'n', count(*) filter (where status = 'PENDING')),
      jsonb_build_object('key', 'IN_PROGRESS', 'n', count(*) filter (where status = 'IN_PROGRESS')),
      jsonb_build_object('key', 'COMPLETED', 'n', count(*) filter (where status = 'COMPLETED')),
      jsonb_build_object('key', 'UNSUCCESSFUL', 'n', count(*) filter (where status = 'UNSUCCESSFUL'))))
  into v
  from follow_up
  where public.rpt_utc_to_kl(created_at) >= p_from::timestamp
    and public.rpt_utc_to_kl(created_at) < (p_to + 1)::timestamp;
  return v;
end;
$$;

-- Card 12: chatbot. Empty until the chatbot logs messages (and fills intent_source).
create or replace function public.rpt_chatbot(p_from date, p_to date) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_base jsonb;
  v_daily jsonb;
  v_intents jsonb;
  v_sources jsonb;
  v_failed bigint;
  v_total bigint;
begin
  perform public.rpt_require_role(array['ADMIN']);
  perform public.rpt_check_range(p_from, p_to);

  -- Message text is never read here, only the labels.
  select coalesce(jsonb_agg(jsonb_build_object(
           'day', to_char(public.rpt_utc_to_kl(sent_at), 'YYYY-MM-DD'), 'sender', sender_type,
           'intent', predicted_intent, 'source', intent_source, 'outcome', action_outcome)), '[]'::jsonb)
  into v_base
  from chat_message
  where public.rpt_utc_to_kl(sent_at) >= p_from::timestamp
    and public.rpt_utc_to_kl(sent_at) < (p_to + 1)::timestamp;

  select count(*) filter (where sender = 'USER'), count(*) filter (where outcome ~* '(fail|error)')
  into v_total, v_failed
  from jsonb_to_recordset(v_base) as d(sender text, outcome text);

  select coalesce(jsonb_agg(jsonb_build_object('day', day, 'n', n) order by day), '[]'::jsonb) into v_daily
  from (select day, count(*) as n from jsonb_to_recordset(v_base) as d(day text, sender text)
        where sender = 'USER' group by day) x;

  select coalesce(jsonb_agg(jsonb_build_object('key', intent, 'n', n) order by n desc, intent), '[]'::jsonb) into v_intents
  from (select coalesce(intent, 'UNKNOWN') as intent, count(*) as n
        from jsonb_to_recordset(v_base) as d(sender text, intent text)
        where sender = 'USER' group by 1) x;

  select coalesce(jsonb_agg(jsonb_build_object('key', source, 'n', n) order by n desc, source), '[]'::jsonb) into v_sources
  from (select coalesce(source, 'NOT_RECORDED') as source, count(*) as n
        from jsonb_to_recordset(v_base) as d(sender text, source text)
        where sender = 'USER' group by 1) x;

  return jsonb_build_object('user_messages', v_total, 'failed_actions', v_failed,
                            'daily', v_daily, 'intents', v_intents, 'sources', v_sources);
end;
$$;

-- ---------------------------------------------------------------------------
-- 7. Grants. Supabase grants EXECUTE to anon and authenticated directly, so revoke
--    from all three, then grant back exactly what is needed.
-- ---------------------------------------------------------------------------
revoke execute on function
  public.rpt_now_kl(), public.rpt_utc_to_kl(timestamp), public.rpt_booked_at_kl(integer, timestamp),
  public.rpt_age_group(date, date), public.rpt_mc_bucket(integer),
  public.rpt_complaint_category(text, text), public.rpt_diagnosis_category(text, text),
  public.rpt_safe(jsonb, integer), public.rpt_safe_pct(jsonb, integer), public.rpt_small(bigint),
  public.rpt_require_role(text[]), public.rpt_check_range(date, date),
  public.rpt_rates_window(timestamp, timestamp, integer),
  public.submit_feedback(integer, integer, text), public.set_feedback_comment_status(integer, text),
  public.get_feedback_summary(), public.get_public_clinic_stats(text),
  public.save_consultation(integer, text, text, text, text, text, integer),
  public.rpt_appointments(date, date), public.rpt_rates(date, date), public.rpt_demand(date, date),
  public.rpt_doctors(date, date), public.rpt_patients(date, date), public.rpt_demographics(date, date),
  public.rpt_health_trends(date, date), public.rpt_diagnosis(date, date), public.rpt_mc(date, date),
  public.rpt_feedback(date, date), public.rpt_follow_up(date, date), public.rpt_chatbot(date, date)
  from public, anon, authenticated;

-- Public (before login too): aggregates only.
grant execute on function public.get_feedback_summary(), public.get_public_clinic_stats(text)
  to anon, authenticated;

-- Logged-in users; each function checks the role itself.
grant execute on function
  public.submit_feedback(integer, integer, text), public.set_feedback_comment_status(integer, text),
  public.save_consultation(integer, text, text, text, text, text, integer),
  public.rpt_appointments(date, date), public.rpt_rates(date, date), public.rpt_demand(date, date),
  public.rpt_doctors(date, date), public.rpt_patients(date, date), public.rpt_demographics(date, date),
  public.rpt_health_trends(date, date), public.rpt_diagnosis(date, date), public.rpt_mc(date, date),
  public.rpt_feedback(date, date), public.rpt_follow_up(date, date), public.rpt_chatbot(date, date)
  to authenticated;
