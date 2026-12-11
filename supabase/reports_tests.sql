-- ============================================================================
-- SmartCare Reports module: TESTS for stage A (run after reports_module.sql).
-- Run the whole file in the SQL Editor. Part 1 stops with an error naming the
-- first failed check; if it ends with "ALL CHECKS PASSED", everything matched.
-- Part 2 is sample calls you can run one at a time to look at the output.
-- Nothing here changes data.
-- ============================================================================

-- ---------------------------------------------------------------------------
-- Part 1: assertions on the helper rules (pure, no data needed)
-- ---------------------------------------------------------------------------
do $$
declare
  r jsonb;
  function_text text;
begin
  -- Age groups (task section 4: 0-12, 13-17, 18-39, 40-59, 60+).
  assert public.rpt_age_group('2014-06-01', '2026-06-01') = '0-12', 'age 12 -> 0-12';
  assert public.rpt_age_group('2013-06-01', '2026-06-01') = '13-17', 'age 13 -> 13-17';
  assert public.rpt_age_group('2008-06-02', '2026-06-01') = '13-17', 'age 17 (day before 18th birthday) -> 13-17';
  assert public.rpt_age_group('2008-06-01', '2026-06-01') = '18-39', 'age 18 -> 18-39';
  assert public.rpt_age_group('1986-06-01', '2026-06-01') = '40-59', 'age 40 -> 40-59';
  assert public.rpt_age_group('1966-06-01', '2026-06-01') = '60+', 'age 60 -> 60+';
  assert public.rpt_age_group(null, '2026-06-01') = 'UNKNOWN', 'no birth date -> UNKNOWN';

  -- MC length buckets (0, 7, 8 and 30 days).
  assert public.rpt_mc_bucket(0) = 'NO_MC', 'MC 0 -> NO_MC';
  assert public.rpt_mc_bucket(2) = '1-2', 'MC 2 -> 1-2';
  assert public.rpt_mc_bucket(5) = '3-5', 'MC 5 -> 3-5';
  assert public.rpt_mc_bucket(7) = '6-7', 'MC 7 -> 6-7';
  assert public.rpt_mc_bucket(8) = '8+', 'MC 8 -> 8+';
  assert public.rpt_mc_bucket(30) = '8+', 'MC 30 -> 8+';

  -- Category mapping: the doctor's code always wins; old text is guessed.
  assert public.rpt_complaint_category('SKIN', 'demam') = 'SKIN', 'saved code wins over text';
  assert public.rpt_complaint_category(null, 'Demam panas 3 hari') = 'FEVER', 'demam -> FEVER';
  assert public.rpt_complaint_category(null, 'batuk dan selsema') = 'COUGH_FLU', 'batuk -> COUGH_FLU';
  assert public.rpt_complaint_category(null, 'Sakit perut') = 'STOMACH', 'perut -> STOMACH';
  assert public.rpt_complaint_category(null, 'acute back pain') = 'MUSCLE_JOINT', 'acute must not match cut';
  assert public.rpt_complaint_category(null, 'something rare') = 'OTHER', 'unknown text -> OTHER';
  assert public.rpt_complaint_category(null, '  ') is null, 'blank -> no category';
  assert public.rpt_diagnosis_category(null, 'Influenza-like illness') = 'ILI', 'influenza -> ILI';
  assert public.rpt_diagnosis_category(null, 'Acute gastroenteritis') = 'GASTROENTERITIS', 'AGE text -> GASTROENTERITIS';
  assert public.rpt_diagnosis_category(null, 'Darah tinggi') = 'HYPERTENSION', 'darah tinggi -> HYPERTENSION';
  assert public.rpt_diagnosis_category('URTI', 'anything') = 'URTI', 'saved diagnosis code wins';

  -- Small-group hiding: total under 20 -> not enough data.
  r := public.rpt_safe('[{"key":"A","n":10},{"key":"B","n":9}]'::jsonb, 20);
  assert (r ->> 'enough')::boolean = false, 'total 19 -> not enough';

  -- One group under 5 -> it AND the next smallest are hidden.
  r := public.rpt_safe('[{"key":"A","n":12},{"key":"B","n":7},{"key":"C","n":6},{"key":"D","n":2}]'::jsonb, 20);
  assert (r ->> 'enough')::boolean, '27 -> enough';
  assert (r -> 'items' -> 3 ->> 'hidden')::boolean, 'D (2) hidden';
  assert (r -> 'items' -> 2 ->> 'hidden')::boolean, 'C (6, next smallest) hidden too';
  assert not (r -> 'items' -> 1 ->> 'hidden')::boolean, 'B (7) shown';
  assert (r -> 'items' -> 0 ->> 'n')::integer = 12, 'A shows 12';
  assert r -> 'items' -> 3 -> 'n' = 'null'::jsonb, 'hidden group has no number';

  -- Two groups under 5 -> only those two hidden.
  r := public.rpt_safe('[{"key":"A","n":15},{"key":"B","n":6},{"key":"C","n":3},{"key":"D","n":4}]'::jsonb, 20);
  assert not (r -> 'items' -> 1 ->> 'hidden')::boolean, 'two hidden: B stays visible';
  assert (r -> 'items' -> 2 ->> 'hidden')::boolean and (r -> 'items' -> 3 ->> 'hidden')::boolean, 'C and D hidden';

  -- Exactly 5 is shown.
  r := public.rpt_safe('[{"key":"A","n":15},{"key":"B","n":5}]'::jsonb, 20);
  assert not (r -> 'items' -> 1 ->> 'hidden')::boolean, '5 is shown';

  -- Percentages only: no "n" key at all.
  r := public.rpt_safe_pct('[{"key":"FEMALE","n":12},{"key":"MALE","n":10}]'::jsonb, 20);
  assert not ((r -> 'items' -> 0) ? 'n'), 'pct-only output has no counts';
  assert (r -> 'items' -> 0 ->> 'pct')::numeric = 54.5, 'pct 12/22 = 54.5';

  -- Public periods: only the presets are accepted.
  begin
    perform public.get_public_clinic_stats('2026-01-01');
    raise exception 'free dates must be refused';
  exception when others then
    assert sqlerrm like '[SC]%', 'free dates give a friendly [SC] error';
  end;

  -- Public function output never contains a name, IC number or comment text of a
  -- review that is not APPROVED.
  function_text := public.get_public_clinic_stats('YEAR')::text || public.get_feedback_summary()::text;
  assert not exists (select 1 from patient p where length(p.full_name) > 3 and position(p.full_name in function_text) > 0),
    'a patient name appeared in public output';
  assert not exists (select 1 from user_account u where u.ic_number is not null and position(u.ic_number in function_text) > 0),
    'an IC number appeared in public output';
  assert not exists (select 1 from feedback f where f.comment_status <> 'APPROVED' and length(f.comment) > 3
                     and position(f.comment in function_text) > 0),
    'a comment that is not approved appeared in public output';

  raise notice 'ALL CHECKS PASSED';
end $$;

-- ---------------------------------------------------------------------------
-- Part 2: sample calls (run one at a time). In the SQL Editor you are the
-- database owner, so the admin functions run without a login.
-- ---------------------------------------------------------------------------
-- select public.get_public_clinic_stats('MONTH');
-- select public.get_public_clinic_stats('3_MONTHS');
-- select public.get_public_clinic_stats('YEAR');
-- select public.get_feedback_summary();
-- select public.rpt_appointments(current_date - 90, current_date);
-- select public.rpt_rates(current_date - 90, current_date);
-- select public.rpt_demand(current_date - 90, current_date);
-- select public.rpt_doctors(current_date - 90, current_date);
-- select public.rpt_patients(current_date - 90, current_date);
-- select public.rpt_demographics(current_date - 90, current_date);
-- select public.rpt_health_trends(current_date - 90, current_date);
-- select public.rpt_diagnosis(current_date - 90, current_date);
-- select public.rpt_mc(current_date - 90, current_date);
-- select public.rpt_feedback(current_date - 90, current_date);
-- select public.rpt_follow_up(current_date - 90, current_date);
-- select public.rpt_chatbot(current_date - 90, current_date);

-- Grants: public functions open to anon, admin functions not.
-- select p.proname,
--        has_function_privilege('anon', p.oid, 'execute') as anon,
--        has_function_privilege('authenticated', p.oid, 'execute') as logged_in
-- from pg_proc p join pg_namespace n on n.oid = p.pronamespace
-- where n.nspname = 'public'
--   and (p.proname like 'rpt\_%' or p.proname in ('get_public_clinic_stats', 'get_feedback_summary',
--        'submit_feedback', 'set_feedback_comment_status', 'save_consultation'))
-- order by 1;
-- Expected: anon = true only for get_public_clinic_stats and get_feedback_summary;
-- every rpt_* helper (rpt_safe, rpt_age_group, ...) false for both.

-- ---------------------------------------------------------------------------
-- Part 3 (after stage B): the same checks over the internet with the ANON key, as
-- anyone holding the app would. Run in PowerShell. Put your project URL and anon key
-- in the two variables first (from local.properties; never commit them).
-- ---------------------------------------------------------------------------
-- $u = "https://YOUR-PROJECT.supabase.co"; $k = "YOUR-ANON-KEY"
-- $h = @{ apikey = $k; Authorization = "Bearer $k"; "Content-Type" = "application/json" }
-- foreach ($t in "patient","medical_history","appointment","feedback","chat_message") {
--   try { $r = Invoke-RestMethod "$u/rest/v1/$t?select=*&limit=5" -Headers $h; "$t -> $($r.Count) rows" }
--   catch { "$t -> refused ($($_.Exception.Response.StatusCode.value__))" } }
-- Expected: 0 rows or refused (401/403) for every table.
-- Invoke-RestMethod "$u/rest/v1/rpc/get_feedback_summary" -Method Post -Headers $h -Body '{}' | ConvertTo-Json -Depth 6
-- Invoke-RestMethod "$u/rest/v1/rpc/get_public_clinic_stats" -Method Post -Headers $h -Body '{"p_period":"YEAR"}' | ConvertTo-Json -Depth 6
-- Expected: aggregates only, no names, IC numbers or unapproved comments.
-- Invoke-RestMethod "$u/rest/v1/rpc/rpt_appointments" -Method Post -Headers $h -Body '{"p_from":"2026-01-01","p_to":"2026-12-31"}'
-- Expected: refused (anon has no right to the admin functions).
