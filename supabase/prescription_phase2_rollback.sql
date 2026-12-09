-- Fail-closed rollback. Preserves all issued data, structured columns, and table protection.
-- Disable app access first. Reapplying the installation SQL as-is after rollback is unsupported.
-- For a re-deploy, reuse its reviewed function definitions and grants, without re-adding columns.
BEGIN;
DROP FUNCTION IF EXISTS public.issue_visit_prescription(integer,jsonb);
DROP FUNCTION IF EXISTS public.get_visit_prescription(integer);
DROP FUNCTION IF EXISTS public.list_prescription_appointments();
DROP FUNCTION IF EXISTS rx_private.document(integer);
DROP FUNCTION IF EXISTS rx_private.valid_item(jsonb);
DROP FUNCTION IF EXISTS rx_private.doctor_id();
DROP SCHEMA IF EXISTS rx_private;
COMMIT;
