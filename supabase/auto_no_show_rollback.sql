-- ============================================================================
-- SmartCare: UNDO auto_no_show.sql.
-- Stops the 5-minute job and removes auto_mark_no_show. Appointments it already
-- marked NO_SHOW stay NO_SHOW (their appointment_event_log lines say so).
-- Missed appointments then wait for staff to press "No-show" again.
-- ============================================================================

select cron.unschedule(jobid) from cron.job where jobname = 'smartcare-auto-no-show';

drop function if exists public.auto_mark_no_show(integer);
