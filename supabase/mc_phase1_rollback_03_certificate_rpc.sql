-- Roll back 03 first. Keep certificates, RLS and revoked privileges.
BEGIN;
SET LOCAL lock_timeout = '5s';
DROP FUNCTION IF EXISTS public.get_medical_certificate(integer);
DROP FUNCTION IF EXISTS public.issue_medical_certificate(integer, integer);
DROP FUNCTION IF EXISTS public.get_mc_issue_context(integer);
DROP FUNCTION IF EXISTS mc_private.readable_mc(integer);
DROP FUNCTION IF EXISTS mc_private.actor_account_id();
ALTER TABLE public.medical_certificate
    DROP CONSTRAINT IF EXISTS medical_certificate_leave_dates_order_chk;
COMMIT;
