-- Emergency fail-closed rollback of 01. Disable the Phase 1 API first.
-- This pauses Android signup and gender edits. It preserves doctor directory
-- reads and never restores the former identity writes or TRUNCATE grants.
BEGIN;
SET LOCAL lock_timeout = '5s';
DO $$
BEGIN
    IF to_regprocedure('public.issue_medical_certificate(integer,integer)') IS NOT NULL
       OR to_regprocedure('public.get_mc_issue_context(integer)') IS NOT NULL
       OR to_regprocedure('public.get_medical_certificate(integer)') IS NOT NULL THEN
        RAISE EXCEPTION 'Disable all Phase 1 MC endpoints first';
    END IF;
END;
$$;
REVOKE INSERT (email, ic_number, phone_number, role)
    ON public.user_account FROM authenticated;
REVOKE INSERT (user_id, full_name, date_of_birth, gender), UPDATE (gender)
    ON public.patient FROM authenticated;
DROP POLICY IF EXISTS mc_phase1_patient_signup_guard ON public.user_account;
DROP POLICY IF EXISTS mc_phase1_patient_profile_insert_guard ON public.patient;
DROP POLICY IF EXISTS mc_phase1_patient_gender_update_guard ON public.patient;
COMMIT;
