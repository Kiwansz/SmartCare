-- Clinic Insights: completed visits per month for the chosen period.
-- "This year" shows January to this month, "3 months" the last three months.
-- Adds visits.by_month and visits.period_total to get_public_clinic_stats; the old
-- visits.this_month / visits.last_month stay, so older app versions keep working.
-- Same function as in reports_module.sql (kept in step). Rollback: insights_visits_monthly_rollback.sql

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

grant execute on function public.get_public_clinic_stats(text) to anon, authenticated;
