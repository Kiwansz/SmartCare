-- For approval: one read-only MC-specific RPC. Apply after the deployed MC and shared security migrations.
-- Before applying, confirm appointment_slot.slot_start type and storage convention:
-- timestamptz is converted to Malaysia time; a plain timestamp must already be Malaysia wall time.
-- This migration does not change table grants, RLS policies, or existing functions.
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF current_user <> 'postgres'
       OR NOT EXISTS (SELECT FROM pg_roles WHERE rolname = current_user AND rolbypassrls)
       OR pg_has_role('anon', current_user, 'MEMBER')
       OR pg_has_role('authenticated', current_user, 'MEMBER') THEN
        RAISE EXCEPTION 'Use the protected postgres function owner';
    END IF;
    IF to_regprocedure('mc_private.actor_account_id()') IS NULL
       OR to_regprocedure('public.get_mc_issue_context(integer)') IS NULL
       OR to_regprocedure('public.get_medical_certificate(integer)') IS NULL
       OR NOT EXISTS (SELECT FROM pg_policies WHERE schemaname = 'public'
           AND tablename = 'doctor' AND policyname = 'mc_phase1_doctor_directory_read') THEN
        RAISE EXCEPTION 'Verify that shared security and the existing MC migration are deployed';
    END IF;
    IF NOT EXISTS (
        SELECT FROM information_schema.columns WHERE table_schema = 'public'
            AND table_name = 'appointment_slot' AND column_name = 'slot_start'
            AND data_type IN ('timestamp without time zone', 'timestamp with time zone')
    ) THEN RAISE EXCEPTION 'Unexpected appointment slot timestamp type'; END IF;
    IF EXISTS (
        SELECT FROM unnest(ARRAY['anon','authenticated']) AS roles(actor)
        CROSS JOIN (VALUES ('public.appointment','slot_id'), ('public.appointment','patient_id'),
            ('public.appointment','booking_status'), ('public.appointment_slot','doctor_id'),
            ('public.doctor','user_id'), ('public.doctor','is_active'),
            ('public.user_account','email'), ('public.user_account','role'), ('public.user_account','account_status')
        ) v(relation, column_name)
        WHERE has_column_privilege(roles.actor, v.relation, v.column_name, 'UPDATE')
    ) THEN RAISE EXCEPTION 'Client role can modify trusted identity or assignment columns'; END IF;
END;
$$;

CREATE FUNCTION public.list_doctor_mc_visits()
RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
SET timezone = 'Asia/Kuala_Lumpur'
AS $$
    SELECT coalesce(jsonb_agg(jsonb_build_object(
        'appointment_id', a.appointment_id,
        'patient_name', p.full_name,
        'appointment_time', to_char(s.slot_start::timestamp, 'YYYY-MM-DD"T"HH24:MI:SS.US'),
        'mc_issued', EXISTS (
            SELECT FROM public.medical_certificate m WHERE m.appointment_id = a.appointment_id
        )
    ) ORDER BY s.slot_start DESC, a.appointment_id DESC), '[]'::jsonb)
    FROM public.appointment a
    JOIN public.appointment_slot s ON s.slot_id = a.slot_id
    JOIN public.patient p ON p.patient_id = a.patient_id
    JOIN public.doctor d ON d.doctor_id = s.doctor_id
    JOIN public.user_account u ON u.user_id = d.user_id
    WHERE a.booking_status = 'COMPLETED'
      AND u.user_id = mc_private.actor_account_id()
      AND u.role = 'DOCTOR' AND u.account_status = 'ACTIVE' AND d.is_active IS TRUE
      AND nullif(btrim(p.full_name), '') IS NOT NULL
      AND nullif(btrim(d.full_name), '') IS NOT NULL
      AND s.slot_start IS NOT NULL AND isfinite(s.slot_start);
$$;

REVOKE ALL ON FUNCTION public.list_doctor_mc_visits() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.list_doctor_mc_visits() TO authenticated;

DO $$
BEGIN
    IF has_function_privilege('anon', 'public.list_doctor_mc_visits()', 'EXECUTE')
       OR NOT has_function_privilege('authenticated', 'public.list_doctor_mc_visits()', 'EXECUTE') THEN
        RAISE EXCEPTION 'Unexpected MC visit list execution privileges';
    END IF;
END;
$$;

COMMIT;
