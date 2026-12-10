-- ============================================================================
-- SmartCare Reports module: DEMO SEED (fake data only, for the report charts).
-- Run AFTER reports_module.sql. Remove everything with reports_demo_remove.sql.
--
-- * Every row made here is listed in public.reports_demo_rows, so removal is exact.
-- * Fake people only: names start with "DEMO", emails end with @example.invalid
--   (a domain that can never receive mail), no IC numbers, no phone numbers.
-- * About 150 appointments from 3 months ago to 2 weeks ahead, about 60 reviews
--   (approved, pending, hidden, too short, no comment), complaint and diagnosis
--   categories from the consultation lists, MCs (some longer than 7 days),
--   follow-ups and chatbot messages.
-- * Some groups are kept small on purpose so the "<5" hiding can be shown:
--   age 13-17 (3 patients), gender OTHER (2), one-star reviews, rare illnesses.
-- * Old-style rows: a few consultations have no category (Malay free text), so the
--   "approximate" label shows. One "Others" row has typed text that must never
--   appear in any report.
-- * The DEMO doctors and patients cannot log in (no Supabase Auth user).
-- ============================================================================

create table if not exists public.reports_demo_rows (
  tbl text not null,
  id integer not null,
  primary key (tbl, id)
);
alter table public.reports_demo_rows enable row level security;
revoke all on table public.reports_demo_rows from anon, authenticated;

do $$
declare
  v_now timestamp := (now() at time zone 'Asia/Kuala_Lumpur');
  v_today date := (now() at time zone 'Asia/Kuala_Lumpur')::date;
  v_doctors integer[] := '{}';
  v_patients integer[] := '{}';
  v_patient_users integer[] := '{}';
  v_uid integer;
  v_id integer;
  v_age integer;
  v_gender text;
  v_day date;
  v_count integer;
  v_hour integer;
  v_min integer;
  v_ts timestamp;
  v_doc integer;
  v_pat integer;
  v_status text;
  v_r double precision;
  v_slot integer;
  v_appt integer;
  v_code integer := 0;
  v_case integer;
  v_days integer;
  v_rating integer;
  v_comment text;
  v_cstatus text;
  v_session integer;
  v_intent text;
  i integer;
  k integer;
  -- Consultation cases: complaint code, complaint text, diagnosis code, diagnosis text,
  -- shortest and longest MC (0 = usually no MC).
  c_ccode text[] := array['COUGH_FLU','COUGH_FLU','FEVER','COUGH_FLU','COUGH_FLU','CHEST_BREATHING','STOMACH',
    'STOMACH','URINARY','HEADACHE','HEADACHE','CHECKUP','CHECKUP','MUSCLE_JOINT','SKIN','EYE_EAR','EYE_EAR',
    'FEVER','INJURY','OTHER'];
  c_ctext text[] := array['Cough','Sore throat','Fever','Cough','Runny or blocked nose','Shortness of breath',
    'Diarrhoea','Abdominal pain','Painful urination','Headache','Headache','Health check-up','Health check-up',
    'Back pain','Skin rash or itch','Eye redness or pain','Ear pain','Fever','Injury',
    'DEMO typed complaint: tingling in both hands'];
  c_dcode text[] := array['URTI','PHARYNGITIS_TONSILLITIS','ILI','BRONCHITIS','ALLERGIC_RHINITIS','ASTHMA',
    'GASTROENTERITIS','GASTRITIS_DYSPEPSIA','UTI','TENSION_HEADACHE','MIGRAINE','HYPERTENSION','T2DM',
    'MUSCULOSKELETAL','DERMATITIS','CONJUNCTIVITIS','OTITIS_MEDIA','VIRAL_FEVER','MUSCULOSKELETAL','OTHER'];
  c_dtext text[] := array['Acute upper respiratory tract infection','Acute pharyngitis or tonsillitis',
    'Influenza-like illness','Acute bronchitis','Allergic rhinitis','Asthma','Acute gastroenteritis',
    'Gastritis or dyspepsia','Urinary tract infection','Tension-type headache','Migraine','Hypertension',
    'Type 2 diabetes mellitus','Musculoskeletal pain','Dermatitis or eczema','Acute conjunctivitis',
    'Otitis media','Viral fever','Musculoskeletal pain','DEMO typed diagnosis: carpal tunnel syndrome'];
  c_mc_min integer[] := array[1,1,3,2,0,1,1,0,1,0,1,0,0,1,0,1,1,2,1,0];
  c_mc_max integer[] := array[3,3,10,4,0,2,3,1,2,1,1,0,0,3,0,2,1,3,5,0];
  -- How often each case happens (index into the case arrays, repeated by weight).
  -- Earlier months: URTI leads. Last 30 days: influenza-like illness rises.
  w_early integer[] := array[1,1,1,1,1,1,2,2,2,3,3,4,4,5,5,6,7,7,7,8,8,9,10,10,11,12,12,13,14,14,15,16,17,18,19,20];
  w_late integer[]  := array[1,1,1,1,2,2,3,3,3,3,3,3,3,3,4,5,6,7,7,8,9,10,12,13,14,15,16,18,18,19];
  c_hours integer[] := array[9,9,10,10,10,10,11,11,11,14,14,15,15,16];
  good_comments text[] := array[
    'The doctor explained everything clearly and kindly.',
    'Short waiting time and friendly staff at the counter.',
    'Very clean clinic and the booking in the app was easy.',
    'Doctor was patient and answered all my questions.',
    'Check-in with the code was quick, thank you.',
    'Waiting time was a bit long but the treatment was good.',
    'Nurse was helpful and the medicine instructions were clear.',
    'Good service, I will come back to this clinic.'];
begin
  if exists (select 1 from public.reports_demo_rows) then
    raise exception 'Demo data is already loaded. Run reports_demo_remove.sql first.';
  end if;
  perform setseed(0.2026);

  -- Three DEMO doctors (two general, one specialist).
  for i in 1..3 loop
    insert into user_account (email, role, account_status, must_change_password, created_at)
    values (format('demo.doctor%s@example.invalid', i), 'DOCTOR', 'ACTIVE', false,
            (now() at time zone 'UTC') - interval '150 days')
    returning user_id into v_uid;
    insert into reports_demo_rows values ('user_account', v_uid);
    insert into doctor (user_id, full_name, doctor_type, specialization, is_active)
    values (v_uid, format('DEMO Doctor %s', chr(64 + i)),
            case when i = 3 then 'SPECIALIST' else 'GENERAL' end,
            case when i = 3 then 'Paediatrics' end, true)
    returning doctor_id into v_id;
    insert into reports_demo_rows values ('doctor', v_id);
    v_doctors := v_doctors || v_id;
  end loop;

  -- 48 DEMO patients. Age groups: 0-12 (6), 13-17 (3, small on purpose), 18-39 (20),
  -- 40-59 (12), 60+ (7). Gender: two OTHER and one not stated, the rest mixed.
  for i in 1..48 loop
    v_age := case when i <= 3 then 14 + (i % 3)
                  when i <= 9 then 3 + i
                  when i <= 29 then 19 + (i * 3) % 20
                  when i <= 41 then 40 + (i * 7) % 19
                  else 61 + (i * 5) % 20 end;
    v_gender := case when i in (5, 22) then 'OTHER' when i = 11 then null
                     when i % 2 = 0 then 'FEMALE' else 'MALE' end;
    insert into user_account (email, role, account_status, must_change_password, created_at)
    values (format('demo.patient%s@example.invalid', i), 'PATIENT', 'ACTIVE', false,
            (now() at time zone 'UTC') - make_interval(days => 2 + floor(random() * 95)::integer,
                                                      hours => floor(random() * 12)::integer))
    returning user_id into v_uid;
    insert into reports_demo_rows values ('user_account', v_uid);
    insert into patient (user_id, full_name, date_of_birth, gender)
    values (v_uid, format('DEMO Patient %s', i), v_today - (v_age * 365 + (i * 37) % 300), v_gender)
    returning patient_id into v_id;
    insert into reports_demo_rows values ('patient', v_id);
    v_patients := v_patients || v_id;
    v_patient_users := v_patient_users || v_uid;
  end loop;

  -- Appointments, Monday to Saturday, from 92 days ago to 13 days ahead.
  -- Every slot gets its own start time (slot_start is unique in this schema), at :10 or :40.
  for v_day in select d::date from generate_series(v_today - 92, v_today + 13, interval '1 day') d loop
    continue when extract(isodow from v_day) = 7;
    v_count := 1 + (random() < 0.55)::integer + (extract(isodow from v_day) = 4)::integer;
    for k in 1..v_count loop
      v_hour := c_hours[1 + floor(random() * array_length(c_hours, 1))::integer];
      if extract(isodow from v_day) = 4 and random() < 0.5 then v_hour := 10; end if;
      v_min := case when random() < 0.5 then 10 else 40 end;
      v_ts := v_day + make_interval(hours => v_hour, mins => v_min);
      if exists (select 1 from appointment_slot where slot_start = v_ts) then
        v_ts := v_day + make_interval(hours => v_hour, mins => 50 - v_min);
        continue when exists (select 1 from appointment_slot where slot_start = v_ts);
      end if;
      v_doc := v_doctors[1 + floor(random() * 3)::integer];
      v_pat := v_patients[1 + floor(random() * 48)::integer];

      v_r := random();
      v_status := case
        when v_ts > v_now then 'BOOKED'
        when v_day > v_today - 30 then
          case when v_r < 0.66 then 'COMPLETED' when v_r < 0.80 then 'NO_SHOW'
               when v_r < 0.90 then 'CANCELLED' when v_r < 0.95 then 'RESCHEDULED' else 'COMPLETED' end
        else
          case when v_r < 0.74 then 'COMPLETED' when v_r < 0.80 then 'NO_SHOW'
               when v_r < 0.90 then 'CANCELLED' when v_r < 0.95 then 'RESCHEDULED' else 'COMPLETED' end
      end;

      insert into appointment_slot (doctor_id, slot_start, slot_end, capacity, slot_status)
      values (v_doc, v_ts, v_ts + interval '20 minutes', 1,
              case when v_status in ('CANCELLED', 'RESCHEDULED') then case when v_ts > v_now then 'OPEN' else 'CLOSED' end
                   else 'FULL' end)
      returning slot_id into v_slot;
      insert into reports_demo_rows values ('appointment_slot', v_slot);

      v_code := v_code + 1;
      insert into appointment (patient_id, slot_id, booking_status, booking_channel, booked_at, checkin_code,
                               cancelled_at, cancellation_reason)
      values (v_pat, v_slot, v_status, 'APP',
              -- booked 1 to 14 days before, stored in UTC like the column default
              v_ts - make_interval(days => 1 + floor(random() * 14)::integer, hours => 8 + floor(random() * 6)::integer),
              'DEMO' || lpad(v_code::text, 6, '0'),
              case when v_status = 'CANCELLED' then
                v_ts - case when random() < 0.3 then interval '5 hours' else interval '3 days' end end,
              case when v_status = 'CANCELLED' then 'DEMO cancellation' end)
      returning appointment_id into v_appt;
      insert into reports_demo_rows values ('appointment', v_appt);

      -- An empty slot now and then, so utilisation is below 100%.
      if random() < 0.25 and not exists (select 1 from appointment_slot where slot_start = v_ts + interval '3 hours') then
        insert into appointment_slot (doctor_id, slot_start, slot_end, capacity, slot_status)
        values (v_doc, v_ts + interval '3 hours', v_ts + interval '3 hours 20 minutes', 1,
                case when v_ts + interval '3 hours' > v_now then 'OPEN' else 'CLOSED' end)
        returning slot_id into v_slot;
        insert into reports_demo_rows values ('appointment_slot', v_slot);
      end if;

      continue when v_status <> 'COMPLETED';

      -- Consultation record.
      v_case := case when v_day > v_today - 30 then w_late[1 + floor(random() * array_length(w_late, 1))::integer]
                     else w_early[1 + floor(random() * array_length(w_early, 1))::integer] end;
      if v_day < v_today - 60 and random() < 0.25 then
        -- Old-style row: no category, Malay free text (the report guesses and marks it approximate).
        insert into medical_history (patient_id, appointment_id, doctor_id, chief_complaint, diagnosis, notes, recorded_at)
        values (v_pat, v_appt, v_doc,
                case when random() < 0.5 then 'Demam dan batuk' else 'Sakit perut dan cirit-birit' end,
                case when random() < 0.5 then 'Demam virus' else 'Acute gastroenteritis' end,
                'DEMO note', v_ts - interval '8 hours' + interval '25 minutes')
        returning history_id into v_id;
      else
        insert into medical_history (patient_id, appointment_id, doctor_id, chief_complaint, complaint_category,
                                     diagnosis, diagnosis_category, notes, recorded_at)
        values (v_pat, v_appt, v_doc, c_ctext[v_case], c_ccode[v_case], c_dtext[v_case], c_dcode[v_case],
                'DEMO note', v_ts - interval '8 hours' + interval '25 minutes')
        returning history_id into v_id;
      end if;
      insert into reports_demo_rows values ('medical_history', v_id);

      -- Medical certificate.
      v_days := c_mc_min[v_case] + floor(random() * (c_mc_max[v_case] - c_mc_min[v_case] + 1))::integer;
      if v_days > 0 then
        insert into medical_certificate (appointment_id, patient_id, doctor_id, start_date, end_date, issued_at)
        values (v_appt, v_pat, v_doc, v_day, v_day + (v_days - 1), v_ts - interval '8 hours' + interval '30 minutes')
        returning mc_id into v_id;
        insert into reports_demo_rows values ('medical_certificate', v_id);
      end if;

      -- Review (about 3 in 5 completed visits).
      if random() < 0.62 then
        v_r := random();
        v_rating := case when v_r < 0.45 then 5 when v_r < 0.75 then 4 when v_r < 0.90 then 3
                         when v_r < 0.96 then 2 else 1 end;
        v_r := random();
        v_cstatus := case when v_r < 0.45 then 'APPROVED' when v_r < 0.80 then 'PENDING' else 'HIDDEN' end;
        v_comment := case
          when random() < 0.12 then null
          when v_cstatus = 'HIDDEN' then 'DEMO hidden comment: please call me at 012-0000000'
          when random() < 0.12 then 'Good'
          else good_comments[1 + floor(random() * array_length(good_comments, 1))::integer] end;
        insert into feedback (appointment_id, patient_id, rating, comment, comment_status, submitted_at)
        values (v_appt, v_pat, v_rating, v_comment, v_cstatus, v_ts - interval '8 hours' + interval '1 day')
        returning feedback_id into v_id;
        insert into reports_demo_rows values ('feedback', v_id);
      end if;

      -- Follow-up (about 1 in 7 completed visits).
      if random() < 0.15 then
        v_r := random();
        insert into follow_up (appointment_id, followup_type, status, due_date, completed_at, outcome_note, created_at)
        values (v_appt, (array['CALL', 'SMS', 'REVISIT'])[1 + floor(random() * 3)::integer],
                case when v_r < 0.5 then 'COMPLETED' when v_r < 0.65 then 'UNSUCCESSFUL'
                     when v_r < 0.8 then 'IN_PROGRESS' else 'PENDING' end,
                v_day + 7,
                case when v_r < 0.5 then v_ts - interval '8 hours' + interval '5 days' end,
                case when v_r < 0.65 then 'DEMO outcome' end,
                v_ts - interval '8 hours' + interval '1 hour')
        returning followup_id into v_id;
        insert into reports_demo_rows values ('follow_up', v_id);
      end if;
    end loop;
  end loop;

  -- Chatbot: 40 sessions in the last 30 days, 1 to 3 patient messages each with a bot reply.
  for i in 1..40 loop
    v_ts := (now() at time zone 'UTC') - make_interval(days => floor(random() * 30)::integer,
                                                      hours => floor(random() * 10)::integer);
    insert into chat_session (user_id, started_at, ended_at)
    values (v_patient_users[1 + floor(random() * 48)::integer], v_ts, v_ts + interval '4 minutes')
    returning session_id into v_session;
    insert into reports_demo_rows values ('chat_session', v_session);
    for k in 1..(1 + floor(random() * 3)::integer) loop
      v_r := random();
      v_intent := case when v_r < 0.30 then 'BOOK_APPOINTMENT' when v_r < 0.45 then 'CHECK_APPOINTMENT'
                       when v_r < 0.55 then 'CANCEL_APPOINTMENT' when v_r < 0.65 then 'RESCHEDULE_APPOINTMENT'
                       when v_r < 0.85 then 'CLINIC_INFO' else 'FAQ' end;
      v_r := random();
      insert into chat_message (session_id, sender_type, message_text, predicted_intent, intent_confidence,
                                action_outcome, sent_at, intent_source)
      values (v_session, 'USER', 'DEMO message', v_intent, round((0.55 + random() * 0.44)::numeric, 2),
              case when random() < 0.07 then 'FAILED' else 'SUCCESS' end,
              v_ts + make_interval(mins => k),
              case when v_r < 0.75 then 'OWN_MODEL' when v_r < 0.95 then 'AI_API' else 'RULE_FALLBACK' end)
      returning message_id into v_id;
      insert into reports_demo_rows values ('chat_message', v_id);
      insert into chat_message (session_id, sender_type, message_text, sent_at)
      values (v_session, 'BOT', 'DEMO reply', v_ts + make_interval(mins => k, secs => 5))
      returning message_id into v_id;
      insert into reports_demo_rows values ('chat_message', v_id);
    end loop;
  end loop;

  raise notice 'DEMO data loaded: % rows (see reports_demo_rows).', (select count(*) from reports_demo_rows);
end $$;

-- What was loaded:
select tbl, count(*) from public.reports_demo_rows group by tbl order by tbl;
