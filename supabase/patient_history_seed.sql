-- ============================================================================
-- SmartCare: visit history for the 10 test patient accounts
-- (smartcare.clinic.app+patient1@gmail.com ... +patient10@gmail.com).
--
-- * Adds, for each of the 10 patients: 3 to 4 past visits over the last 3 months
--   (finished consultations with complaint and diagnosis categories, some MCs,
--   ratings, follow-ups for check-ups), a few no-shows or cancellations, and one
--   upcoming booking in the next 2 weeks.
-- * Uses the clinic's real (non-DEMO) active doctors.
-- * Every row made here is listed in public.patient_history_rows.
--   patient_history_remove.sql removes exactly those rows. It never removes
--   the 10 accounts themselves.
-- * Contains no passwords. Safe to read before running.
-- ============================================================================

create table if not exists public.patient_history_rows (
  tbl text not null,
  id integer not null,
  primary key (tbl, id)
);
alter table public.patient_history_rows enable row level security;
revoke all on table public.patient_history_rows from anon, authenticated;

do $$
declare
  v_now timestamp := (now() at time zone 'Asia/Kuala_Lumpur');
  v_today date := (now() at time zone 'Asia/Kuala_Lumpur')::date;
  v_doctors integer[];
  v_pats integer[];
  v_pat integer;
  v_doc integer;
  v_day date;
  v_ts timestamp;
  v_slot integer;
  v_appt integer;
  v_id integer;
  v_case integer;
  v_days integer;
  v_rating integer;
  v_r double precision;
  v_n integer;
  v_tries integer;
  v_status text;
  i integer;
  k integer;
  -- Consultation cases: complaint code and text, diagnosis code and text, MC range in days.
  c_ccode text[] := array['COUGH_FLU','FEVER','COUGH_FLU','STOMACH','HEADACHE','CHECKUP','CHECKUP',
    'MUSCLE_JOINT','SKIN','INJURY','COUGH_FLU','URINARY','CHEST_BREATHING','EYE_EAR','STOMACH'];
  c_ctext text[] := array['Cough','Fever','Sore throat','Diarrhoea','Headache','Health check-up',
    'Health check-up','Back pain','Skin rash or itch','Injury','Runny or blocked nose','Painful urination',
    'Shortness of breath','Eye redness or pain','Abdominal pain'];
  c_dcode text[] := array['URTI','ILI','PHARYNGITIS_TONSILLITIS','GASTROENTERITIS','MIGRAINE','HYPERTENSION',
    'T2DM','MUSCULOSKELETAL','DERMATITIS','MUSCULOSKELETAL','ALLERGIC_RHINITIS','UTI','ASTHMA',
    'CONJUNCTIVITIS','GASTRITIS_DYSPEPSIA'];
  c_dtext text[] := array['Acute upper respiratory tract infection','Influenza-like illness',
    'Acute pharyngitis or tonsillitis','Acute gastroenteritis','Migraine','Hypertension',
    'Type 2 diabetes mellitus','Musculoskeletal pain','Dermatitis or eczema','Musculoskeletal pain',
    'Allergic rhinitis','Urinary tract infection','Asthma','Acute conjunctivitis','Gastritis or dyspepsia'];
  c_note text[] := array['Advised rest and plenty of fluids. Review if not better in 3 days.',
    'Paracetamol for fever. Return if fever lasts more than 3 days.',
    'Lozenges and warm fluids. Review if unable to swallow.',
    'Oral rehydration salts. Return if signs of dehydration.',
    'Pain relief given. Keep a headache diary.',
    'Blood pressure reviewed. Continue current medication.',
    'Blood sugar reviewed. Diet advice given, continue medication.',
    'Pain relief and gentle stretching advised.',
    'Moisturiser and mild steroid cream.',
    'Wound cleaned and dressed. Avoid heavy activity.',
    'Antihistamine given. Avoid known triggers.',
    'Antibiotics for 5 days. Drink more water.',
    'Inhaler technique reviewed. Return if breathing worsens.',
    'Eye drops for 5 days. Avoid touching the eyes.',
    'Antacid given. Avoid spicy food and late meals.'];
  c_mc_min integer[] := array[1,2,1,1,0,0,0,1,0,1,0,1,1,1,0];
  c_mc_max integer[] := array[2,3,2,2,1,0,0,3,0,5,0,2,2,2,1];
  -- Cases per patient (patient1 .. patient10), oldest visit first, written as "a,b,c" text.
  p_cases text[] := array['1,8,2', '3,12,5,2', '4,13,1', '11,9,5', '6,6,6,1',
                          '15,7,7', '10,1,2', '7,6,7,8', '14,4,2', '12,15,5'];
  -- Extra visit that did not happen (patient number -> status).
  p_missed_patient integer[] := array[3, 4, 9, 7];
  p_missed_status text[] := array['NO_SHOW', 'CANCELLED', 'NO_SHOW', 'CANCELLED'];
  c_hours integer[] := array[9,9,10,10,10,11,11,14,15,16];
  c_reasons text[] := array['Follow-up review','Cough and flu','General check-up','Blood pressure review',
    'Fever','Back pain','Skin rash','Blood sugar review','Headache','Stomach ache'];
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
  if exists (select 1 from patient_history_rows) then
    raise exception 'History is already loaded. Run patient_history_remove.sql first.';
  end if;
  perform setseed(0.1112);

  -- The 10 test patients, in order patient1 .. patient10.
  select array_agg(p.patient_id order by n.nr) into v_pats
    from generate_series(1, 10) as n(nr)
    join user_account u on lower(u.email) = format('smartcare.clinic.app+patient%s@gmail.com', n.nr)
    join patient p on p.user_id = u.user_id;
  if coalesce(array_length(v_pats, 1), 0) <> 10 then
    raise exception 'Expected 10 test patients but found %. Check the 10 accounts were created.',
      coalesce(array_length(v_pats, 1), 0);
  end if;

  -- Real active doctors only (no DEMO doctors).
  select array_agg(d.doctor_id order by d.doctor_id) into v_doctors
    from doctor d join user_account u on u.user_id = d.user_id
   where d.is_active and d.full_name not ilike 'DEMO%' and u.email not ilike '%@example.invalid';
  if coalesce(array_length(v_doctors, 1), 0) = 0 then
    raise exception 'No active doctors found.';
  end if;

  for i in 1..10 loop
    v_pat := v_pats[i];
    v_doc := v_doctors[1 + (i - 1) % array_length(v_doctors, 1)];   -- usual doctor
    v_n := array_length(string_to_array(p_cases[i], ','), 1);

    -- Past visits, spread over the last 3 months (plus one missed visit for some patients).
    for k in 1..(v_n + case when i = any (p_missed_patient) then 1 else 0 end) loop
      if k <= v_n then
        v_case := (string_to_array(p_cases[i], ','))[k]::integer;
        v_status := 'COMPLETED';
        v_day := v_today - (86 - (k - 1) * (80 / v_n) - (i * 3) % 7);
      else
        v_status := p_missed_status[array_position(p_missed_patient, i)];
        v_day := v_today - (10 + i % 5);
      end if;
      if extract(isodow from v_day) = 7 then v_day := v_day + 1; end if;
      if v_day >= v_today then v_day := v_today - 1; end if;

      -- Free start time (slot_start is unique), at :00 or :20.
      v_tries := 0;
      loop
        v_ts := v_day + make_interval(hours => c_hours[1 + floor(random() * array_length(c_hours, 1))::integer],
                                      mins => case when random() < 0.5 then 0 else 20 end);
        exit when not exists (select 1 from appointment_slot where slot_start = v_ts);
        v_tries := v_tries + 1;
        if v_tries > 30 then raise exception 'No free time found on %', v_day; end if;
      end loop;

      -- Sometimes another doctor sees them.
      v_doc := case when random() < 0.25 then v_doctors[1 + floor(random() * array_length(v_doctors, 1))::integer]
                    else v_doctors[1 + (i - 1) % array_length(v_doctors, 1)] end;

      insert into appointment_slot (doctor_id, slot_start, slot_end, capacity, slot_status)
      values (v_doc, v_ts, v_ts + interval '20 minutes', 1,
              case when v_status = 'CANCELLED' then 'CLOSED' else 'FULL' end)
      returning slot_id into v_slot;
      insert into patient_history_rows values ('appointment_slot', v_slot);

      insert into appointment (patient_id, slot_id, booking_status, booking_channel, booked_at, checkin_code,
                               cancelled_at, cancellation_reason)
      values (v_pat, v_slot, v_status, 'APP',
              v_ts - make_interval(days => 2 + floor(random() * 10)::integer, hours => 8),
              upper(substr(md5(random()::text || clock_timestamp()::text), 1, 10)),
              case when v_status = 'CANCELLED' then v_ts - interval '2 days' end,
              case when v_status = 'CANCELLED' then 'Unable to attend' end)
      returning appointment_id into v_appt;
      insert into patient_history_rows values ('appointment', v_appt);

      continue when v_status <> 'COMPLETED';

      -- Consultation record.
      insert into medical_history (patient_id, appointment_id, doctor_id, chief_complaint, complaint_category,
                                   diagnosis, diagnosis_category, notes, recorded_at)
      values (v_pat, v_appt, v_doc, c_ctext[v_case], c_ccode[v_case], c_dtext[v_case], c_dcode[v_case],
              c_note[v_case], v_ts - interval '8 hours' + interval '20 minutes')
      returning history_id into v_id;
      insert into patient_history_rows values ('medical_history', v_id);

      -- Medical certificate.
      v_days := c_mc_min[v_case] + floor(random() * (c_mc_max[v_case] - c_mc_min[v_case] + 1))::integer;
      if v_days > 0 then
        insert into medical_certificate (appointment_id, patient_id, doctor_id, start_date, end_date, issued_at)
        values (v_appt, v_pat, v_doc, v_day, v_day + (v_days - 1), v_ts - interval '8 hours' + interval '25 minutes')
        returning mc_id into v_id;
        insert into patient_history_rows values ('medical_certificate', v_id);
      end if;

      -- Rating (about 3 in 4 visits).
      if random() < 0.75 then
        v_r := random();
        v_rating := case when v_r < 0.50 then 5 when v_r < 0.85 then 4 when v_r < 0.95 then 3 else 2 end;
        v_r := random();
        insert into feedback (appointment_id, patient_id, rating, comment, comment_status, submitted_at)
        values (v_appt, v_pat, v_rating,
                case when v_r < 0.15 then null
                     else good_comments[1 + floor(random() * array_length(good_comments, 1))::integer] end,
                case when v_r < 0.70 then 'APPROVED' else 'PENDING' end,
                v_ts - interval '8 hours' + interval '1 day')
        returning feedback_id into v_id;
        insert into patient_history_rows values ('feedback', v_id);
      end if;

      -- Follow-up: check-ups always get a revisit; other visits now and then a call.
      if v_case in (6, 7) or random() < 0.15 then
        insert into follow_up (appointment_id, followup_type, status, due_date, completed_at, outcome_note, created_at)
        values (v_appt,
                case when v_case in (6, 7) then 'REVISIT' else 'CALL' end,
                case when v_day + 14 < v_today then 'COMPLETED' else 'PENDING' end,
                v_day + 14,
                case when v_day + 14 < v_today then (v_day + 14) + interval '2 hours' end,
                case when v_day + 14 < v_today then 'Patient reviewed, stable.' end,
                v_ts - interval '8 hours' + interval '1 hour')
        returning followup_id into v_id;
        insert into patient_history_rows values ('follow_up', v_id);
      end if;
    end loop;

    -- One upcoming booking in the next 2 weeks.
    v_day := v_today + 1 + (i * 5) % 13;
    if extract(isodow from v_day) = 7 then v_day := v_day + 1; end if;
    v_tries := 0;
    loop
      v_ts := v_day + make_interval(hours => c_hours[1 + floor(random() * array_length(c_hours, 1))::integer],
                                    mins => case when random() < 0.5 then 0 else 20 end);
      exit when not exists (select 1 from appointment_slot where slot_start = v_ts);
      v_tries := v_tries + 1;
      if v_tries > 30 then raise exception 'No free time found on %', v_day; end if;
    end loop;
    v_doc := v_doctors[1 + (i - 1) % array_length(v_doctors, 1)];
    insert into appointment_slot (doctor_id, slot_start, slot_end, capacity, slot_status)
    values (v_doc, v_ts, v_ts + interval '20 minutes', 1, 'FULL')
    returning slot_id into v_slot;
    insert into patient_history_rows values ('appointment_slot', v_slot);
    insert into appointment (patient_id, slot_id, booking_status, booking_channel, booked_at, checkin_code, visit_reason)
    values (v_pat, v_slot, 'BOOKED', 'APP', (now() at time zone 'UTC') - interval '1 day',
            upper(substr(md5(random()::text || clock_timestamp()::text), 1, 10)),
            c_reasons[i])
    returning appointment_id into v_appt;
    insert into patient_history_rows values ('appointment', v_appt);
  end loop;

  raise notice 'History loaded: % rows (see patient_history_rows).', (select count(*) from patient_history_rows);
end $$;

-- What was added:
select tbl, count(*) from public.patient_history_rows group by tbl order by tbl;
