-- ============================================================================
-- SmartCare Clinic Insights: "Most common right now" card.
-- Run in the Supabase SQL Editor AFTER reports_module.sql. Safe to run more than once.
-- Undo with supabase/insights_trend_rollback.sql.
--
-- get_public_reason_trend() returns the reasons for visit (complaint categories) of
-- the last 30 days, ranked, and whether each one went up or down compared with the
-- 30 days before. When the last 30 days have fewer than 20 visits it tries 60, then
-- 90 days, so the card is not empty in a quiet month.
--
-- Same privacy rules as get_public_clinic_stats():
--   * aggregates only, no diagnosis, no free text, works before login (anon)
--   * rpt_safe(): groups under 5 hidden, plus the next smallest when exactly one is
--     hidden, nothing at all under 20 visits
--   * percentages only, never counts
--   * the trend is only a word (UP, DOWN, SAME); the earlier percentage never leaves,
--     and there is no trend when the earlier window had fewer than 20 visits.
-- ============================================================================

create or replace function public.get_public_reason_trend() returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare
  v_now timestamp := public.rpt_now_kl();
  v_days integer;
  v_cur jsonb;
  v_prev jsonb;
  v_cur_total integer;
  v_prev_total integer;
  v_safe jsonb;
  v_out jsonb := '[]'::jsonb;
  r record;
  v_now_share numeric;
  v_prev_share numeric;
  v_trend text;
begin
  foreach v_days in array array[30, 60, 90] loop
    -- Reasons in the window, ranked (same grouping as get_public_clinic_stats).
    select coalesce(jsonb_agg(jsonb_build_object('key', cat, 'n', n) order by n desc, cat), '[]'::jsonb),
           coalesce(sum(n), 0)
    into v_cur, v_cur_total
    from (
      select public.rpt_complaint_category(mh.complaint_category, mh.chief_complaint) as cat, count(*) as n
      from medical_history mh
      join appointment a on a.appointment_id = mh.appointment_id
      join appointment_slot s on s.slot_id = a.slot_id
      where s.slot_start > v_now - make_interval(days => v_days) and s.slot_start <= v_now
      group by 1
    ) c
    where cat is not null;
    exit when v_cur_total >= 20;
  end loop;

  v_safe := public.rpt_safe(v_cur, 20);
  if not (v_safe ->> 'enough')::boolean then
    return jsonb_build_object('enough', false, 'window_days', v_days, 'items', '[]'::jsonb);
  end if;

  -- The window just before, same length.
  select coalesce(jsonb_object_agg(cat, n), '{}'::jsonb), coalesce(sum(n), 0)
  into v_prev, v_prev_total
  from (
    select public.rpt_complaint_category(mh.complaint_category, mh.chief_complaint) as cat, count(*) as n
    from medical_history mh
    join appointment a on a.appointment_id = mh.appointment_id
    join appointment_slot s on s.slot_id = a.slot_id
    where s.slot_start > v_now - make_interval(days => 2 * v_days)
      and s.slot_start <= v_now - make_interval(days => v_days)
    group by 1
  ) c
  where cat is not null;

  for r in
    select t.e as item from jsonb_array_elements(v_safe -> 'items') with ordinality as t(e, ord) order by t.ord
  loop
    v_trend := null;
    if not (r.item ->> 'hidden')::boolean and v_prev_total >= 20 then
      v_now_share := (r.item ->> 'pct')::numeric;
      v_prev_share := 100.0 * coalesce((v_prev ->> (r.item ->> 'key'))::integer, 0) / v_prev_total;
      -- A change under 3 percentage points is noise at this clinic's size.
      v_trend := case when v_now_share - v_prev_share >= 3 then 'UP'
                      when v_prev_share - v_now_share >= 3 then 'DOWN'
                      else 'SAME' end;
    end if;
    v_out := v_out || jsonb_build_array((r.item - 'n') || jsonb_build_object('trend', v_trend));
  end loop;

  return jsonb_build_object('enough', true, 'window_days', v_days, 'items', v_out);
end;
$$;

-- Supabase grants EXECUTE to anon and authenticated directly: revoke, then grant back.
revoke execute on function public.get_public_reason_trend() from public, anon, authenticated;
grant execute on function public.get_public_reason_trend() to anon, authenticated;

-- Check after running (read only):
--   select public.get_public_reason_trend();
