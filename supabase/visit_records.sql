-- ============================================================================
-- SmartCare: real visit history, with MCs and prescriptions.
-- Run AFTER prescription_phase2_migration.sql. Safe to run again.
--
-- Part 1: get_visit_records(p_patient_id), read-only.
--   * A patient gets their own finished visits (patient id is ignored).
--   * A doctor with no patient id gets the patients they have seen.
--   * A doctor with a patient id gets that patient's finished visits, only if the
--     patient has an appointment with this doctor.
--   Each visit: date, doctor, complaint, diagnosis, notes, MC dates, medicines.
--
-- Part 2: medicines for the past visits of the 10 test patients
--   (rows made by patient_history_seed.sql). Each new prescription is listed in
--   public.patient_history_rows, so patient_history_remove.sql removes it too.
-- ============================================================================

-- ---------------------------------------------------------------- Part 1
create or replace function public.get_visit_records(p_patient_id integer default null)
returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_role text;
  v_patient integer;
  v_doctor integer;
begin
  select u.role::text into v_role
  from user_account u
  where u.user_id = public.current_user_id() and u.account_status = 'ACTIVE';

  if v_role = 'PATIENT' then
    select p.patient_id into v_patient from patient p where p.user_id = public.current_user_id();
  elsif v_role = 'DOCTOR' then
    select d.doctor_id into v_doctor from doctor d
    where d.user_id = public.current_user_id() and d.is_active;
  end if;
  if v_patient is null and v_doctor is null then
    raise exception '[SC] Visit records are for patients and doctors only.' using hint = 'NOT_ALLOWED';
  end if;

  -- Doctor, no patient chosen: the patients this doctor has seen.
  if v_doctor is not null and p_patient_id is null then
    return jsonb_build_object('mode', 'patients', 'patients', coalesce((
      select jsonb_agg(jsonb_build_object('patient_id', x.patient_id, 'patient_name', x.full_name,
                                          'visits', x.visits, 'last_visit', x.last_visit)
                       order by x.last_visit desc)
      from (
        select p.patient_id, p.full_name, count(*) as visits, max(s.slot_start) as last_visit
        from medical_history h
        join appointment a on a.appointment_id = h.appointment_id
        join appointment_slot s on s.slot_id = a.slot_id
        join patient p on p.patient_id = a.patient_id
        where s.doctor_id = v_doctor
        group by p.patient_id, p.full_name
      ) x
    ), '[]'::jsonb));
  end if;

  if v_doctor is not null then
    if not exists (select 1 from appointment a join appointment_slot s on s.slot_id = a.slot_id
                   where a.patient_id = p_patient_id and s.doctor_id = v_doctor) then
      raise exception '[SC] This patient has no appointment with you.' using hint = 'NOT_ALLOWED';
    end if;
    v_patient := p_patient_id;
  end if;

  return jsonb_build_object(
    'mode', 'visits',
    'patient_name', (select full_name from patient where patient_id = v_patient),
    'visits', coalesce((
      select jsonb_agg(jsonb_build_object(
               'appointment_id', a.appointment_id,
               'slot_start', s.slot_start,
               'doctor_name', d.full_name,
               'complaint', h.chief_complaint,
               'diagnosis', h.diagnosis,
               'notes', h.notes,
               'mc_start', mc.start_date,
               'mc_end', mc.end_date,
               'medicines', coalesce((
                 select jsonb_agg(jsonb_build_object(
                          'name', i.medicine_name,
                          'dose', i.dosage,
                          'frequency', case i.frequency
                              when 'OD' then 'Once daily' when 'BD' then 'Twice daily'
                              when 'TDS' then 'Three times daily' when 'QID' then 'Four times daily'
                              when 'ON' then 'At night' when 'PRN' then 'When needed'
                              when 'STAT' then 'Once, right away' else i.frequency end,
                          'days', i.duration_days,
                          'instructions', i.instructions) order by i.item_id)
                 from prescription rx join prescription_item i on i.prescription_id = rx.prescription_id
                 where rx.appointment_id = a.appointment_id), '[]'::jsonb))
             order by s.slot_start desc)
      from medical_history h
      join appointment a on a.appointment_id = h.appointment_id
      join appointment_slot s on s.slot_id = a.slot_id
      join doctor d on d.doctor_id = s.doctor_id
      left join medical_certificate mc on mc.appointment_id = a.appointment_id
      where a.patient_id = v_patient
    ), '[]'::jsonb));
end;
$$;

revoke execute on function public.get_visit_records(integer) from public, anon;
grant execute on function public.get_visit_records(integer) to authenticated;

-- ---------------------------------------------------------------- Part 2
do $$
declare
  r record;
  m record;
  v_rx integer;
  v_item integer;
  v_count integer := 0;
begin
  if not exists (select 1 from information_schema.columns
                 where table_schema = 'public' and table_name = 'prescription_item' and column_name = 'dose_value') then
    raise exception 'Run prescription_phase2_migration.sql first.';
  end if;
  if to_regclass('public.patient_history_rows') is null then
    raise notice 'No test patient history found. Skipping the medicines.';
    return;
  end if;

  for r in
    select a.appointment_id, a.patient_id, h.doctor_id, h.diagnosis_category, h.recorded_at
    from patient_history_rows t
    join appointment a on t.tbl = 'appointment' and a.appointment_id = t.id
    join medical_history h on h.appointment_id = a.appointment_id
    where not exists (select 1 from prescription p where p.appointment_id = a.appointment_id)
  loop
    v_rx := null;
    for m in
      select * from (values
        ('URTI', 1, 'Paracetamol', 1000, 'mg', 'TDS', 3, 'After food'),
        ('URTI', 2, 'Chlorpheniramine', 4, 'mg', 'TDS', 3, 'May cause drowsiness'),
        ('ILI', 1, 'Paracetamol', 1000, 'mg', 'QID', 3, 'After food'),
        ('PHARYNGITIS_TONSILLITIS', 1, 'Amoxicillin', 500, 'mg', 'TDS', 5, 'Finish the whole course'),
        ('PHARYNGITIS_TONSILLITIS', 2, 'Paracetamol', 1000, 'mg', 'TDS', 3, 'After food'),
        ('GASTROENTERITIS', 1, 'Oral rehydration salts', 1, 'sachet', 'TDS', 3, 'Dissolve in 200 ml of water'),
        ('MIGRAINE', 1, 'Naproxen', 500, 'mg', 'BD', 3, 'After food'),
        ('HYPERTENSION', 1, 'Amlodipine', 5, 'mg', 'OD', 30, 'Take in the morning'),
        ('T2DM', 1, 'Metformin', 500, 'mg', 'BD', 30, 'With meals'),
        ('MUSCULOSKELETAL', 1, 'Diclofenac', 50, 'mg', 'BD', 5, 'After food'),
        ('DERMATITIS', 1, 'Hydrocortisone 1% cream', 1, 'application', 'BD', 7, 'Thin layer on the rash'),
        ('ALLERGIC_RHINITIS', 1, 'Loratadine', 10, 'mg', 'OD', 7, null),
        ('UTI', 1, 'Nitrofurantoin', 100, 'mg', 'BD', 5, 'Finish the whole course'),
        ('ASTHMA', 1, 'Salbutamol inhaler', 2, 'puffs', 'QID', 7, 'Use a spacer'),
        ('CONJUNCTIVITIS', 1, 'Chloramphenicol 0.5% eye drops', 1, 'drop', 'QID', 5, 'Both eyes'),
        ('GASTRITIS_DYSPEPSIA', 1, 'Omeprazole', 20, 'mg', 'OD', 14, 'Before breakfast')
      ) as x(code, n, name, dose, unit, freq, days, instr)
      where x.code = r.diagnosis_category
      order by x.n
    loop
      if v_rx is null then
        insert into prescription (appointment_id, patient_id, doctor_id, prescribed_at)
        values (r.appointment_id, r.patient_id, r.doctor_id, r.recorded_at + interval '5 minutes')
        returning prescription_id into v_rx;
        insert into patient_history_rows values ('prescription', v_rx);
        v_count := v_count + 1;
      end if;
      insert into prescription_item (prescription_id, medicine_name, dosage, frequency, duration_days, instructions,
                                     dose_value, dose_unit, frequency_code, duration_type)
      values (v_rx, m.name, m.dose || ' ' || m.unit, m.freq, m.days, m.instr,
              m.dose, m.unit, m.freq, 'FIXED')
      returning item_id into v_item;
      insert into patient_history_rows values ('prescription_item', v_item);
    end loop;
  end loop;
  raise notice 'Prescriptions added: %', v_count;
end;
$$;

-- Check: number of test visits that now have a prescription.
select 'visit records ready' as result,
       (select count(*) from patient_history_rows where tbl = 'prescription') as test_prescriptions;
