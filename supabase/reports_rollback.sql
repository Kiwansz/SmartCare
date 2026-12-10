-- ============================================================================
-- SmartCare Reports module: ROLLBACK of stage A (reports_module.sql).
-- Run stage B's rollback first if stage B was run (reports_module_rls.sql has it
-- at the bottom). Safe to run more than once.
-- Part 1 removes the new functions and restores submit_feedback exactly as it was
-- on 2026-12-11. Part 2 (commented out) removes the new columns and loses their
-- data (comment approvals, complaint and diagnosis codes); run it only if you are sure.
-- ============================================================================

-- Part 1: functions
drop function if exists public.get_public_clinic_stats(text);
drop function if exists public.get_feedback_summary();
drop function if exists public.set_feedback_comment_status(integer, text);
drop function if exists public.save_consultation(integer, text, text, text, text, text, integer);
drop function if exists public.rpt_appointments(date, date);
drop function if exists public.rpt_rates(date, date);
drop function if exists public.rpt_rates_window(timestamp, timestamp, integer);
drop function if exists public.rpt_demand(date, date);
drop function if exists public.rpt_doctors(date, date);
drop function if exists public.rpt_patients(date, date);
drop function if exists public.rpt_demographics(date, date);
drop function if exists public.rpt_health_trends(date, date);
drop function if exists public.rpt_diagnosis(date, date);
drop function if exists public.rpt_mc(date, date);
drop function if exists public.rpt_feedback(date, date);
drop function if exists public.rpt_follow_up(date, date);
drop function if exists public.rpt_chatbot(date, date);
drop function if exists public.rpt_require_role(text[]);
drop function if exists public.rpt_check_range(date, date);
drop function if exists public.rpt_safe_pct(jsonb, integer);
drop function if exists public.rpt_safe(jsonb, integer);
drop function if exists public.rpt_small(bigint);
drop function if exists public.rpt_complaint_category(text, text);
drop function if exists public.rpt_diagnosis_category(text, text);
drop function if exists public.rpt_mc_bucket(integer);
drop function if exists public.rpt_age_group(date, date);
drop function if exists public.rpt_booked_at_kl(integer, timestamp);
drop function if exists public.rpt_utc_to_kl(timestamp);
drop function if exists public.rpt_now_kl();
drop index if exists public.idx_feedback_comment_status;
drop index if exists public.idx_appointment_slot_id;

-- Original submit_feedback (module 9), copied from the live database on 2026-12-11.
CREATE OR REPLACE FUNCTION public.submit_feedback(p_appointment_id integer, p_rating integer, p_comment text)
 RETURNS integer
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public'
AS $function$
declare
  v_booking text;
  v_patient integer;
  v_cols    text := 'appointment_id, rating, comment';
  v_vals    text;
  v_id      integer;
begin
  if coalesce(public.current_role_name(), '') <> 'PATIENT' then
    raise exception '[SC] Only patients can leave feedback.';
  end if;
  if p_rating is null or p_rating < 1 or p_rating > 5 then
    raise exception '[SC] Please choose between 1 and 5 stars.';
  end if;

  select a.booking_status::text, a.patient_id into v_booking, v_patient
  from appointment a
  join patient p on p.patient_id = a.patient_id
  where a.appointment_id = p_appointment_id
    and p.user_id = public.current_user_id();

  if v_booking is null then
    raise exception '[SC] Appointment not found.';
  end if;
  if v_booking <> 'COMPLETED' then
    raise exception '[SC] You can rate a visit after it has been completed.';
  end if;
  if exists (select 1 from clinic_feedback where appointment_id = p_appointment_id) then
    raise exception '[SC] You have already rated this visit.';
  end if;

  v_vals := format('%L, %L, %L', p_appointment_id, p_rating, nullif(btrim(p_comment), ''));
  -- Some copies of the schema also keep patient_id on feedback.
  if public.clinic_has_column('clinic_feedback', 'patient_id') then
    v_cols := v_cols || ', patient_id';
    v_vals := v_vals || format(', %L', v_patient);
  end if;

  execute format('insert into clinic_feedback (%s) values (%s) returning feedback_id', v_cols, v_vals)
    into v_id;
  return v_id;
end;
$function$;

-- Part 2 (data loss, optional): remove the new columns.
-- alter table public.feedback drop constraint if exists feedback_comment_status_check;
-- alter table public.feedback drop column if exists comment_status;
-- alter table public.medical_history drop constraint if exists medical_history_complaint_category_check;
-- alter table public.medical_history drop constraint if exists medical_history_diagnosis_category_check;
-- alter table public.medical_history drop column if exists complaint_category;
-- alter table public.medical_history drop column if exists diagnosis_category;
-- alter table public.chat_message drop constraint if exists chat_message_intent_source_check;
-- alter table public.chat_message drop column if exists intent_source;
