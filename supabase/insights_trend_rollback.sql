-- Undo supabase/insights_trend.sql. Safe to run more than once.
-- The app keeps working without it: the "Most common right now" card is just not shown.
drop function if exists public.get_public_reason_trend();
