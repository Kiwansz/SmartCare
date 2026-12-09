-- 03: Academic MC RPCs. Apply after 01 and the teammate-authorized
-- complete_visit assignment fix. Do not expose mc_private through PostgREST.
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF current_user <> 'postgres'
       OR NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = current_user AND rolbypassrls)
       OR pg_has_role('anon', current_user, 'MEMBER')
       OR pg_has_role('authenticated', current_user, 'MEMBER') THEN
        RAISE EXCEPTION 'Use the verified protected postgres owner';
    END IF;
    IF NOT EXISTS (
           SELECT 1 FROM pg_policies
           WHERE schemaname = 'public' AND tablename = 'doctor'
             AND policyname = 'mc_phase1_doctor_directory_read'
       ) THEN
        RAISE EXCEPTION 'Apply shared migration 01 first';
    END IF;
    IF to_regprocedure('public.issue_medical_certificate(integer,date,date,text)') IS NOT NULL THEN
        RAISE EXCEPTION 'Review and remove the superseded date-taking RPC before proceeding';
    END IF;
END;
$$;

LOCK TABLE public.medical_certificate IN ACCESS EXCLUSIVE MODE;
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.medical_certificate)
       OR EXISTS (
           SELECT 1 FROM pg_policies
           WHERE schemaname = 'public' AND tablename = 'medical_certificate'
       ) THEN
        RAISE EXCEPTION 'Review existing MC rows or policies before rollout';
    END IF;
    IF pg_get_serial_sequence('public.medical_certificate', 'mc_id')::regclass
       IS DISTINCT FROM 'public.medical_certificate_mc_id_seq'::regclass THEN
        RAISE EXCEPTION 'Unexpected MC sequence';
    END IF;
END;
$$;

-- Private namespace for authorization helpers only. No artwork is stored here.
CREATE SCHEMA IF NOT EXISTS mc_private AUTHORIZATION postgres;
REVOKE ALL ON SCHEMA mc_private FROM PUBLIC, anon, authenticated;

ALTER TABLE public.medical_certificate ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.medical_certificate ADD CONSTRAINT medical_certificate_leave_dates_order_chk
    CHECK (end_date >= start_date);
REVOKE ALL ON TABLE public.medical_certificate FROM PUBLIC, anon, authenticated;
REVOKE ALL (mc_id, appointment_id, patient_id, doctor_id, start_date, end_date, reason, issued_at)
    ON TABLE public.medical_certificate FROM PUBLIC, anon, authenticated;
REVOKE ALL ON SEQUENCE public.medical_certificate_mc_id_seq FROM PUBLIC, anon, authenticated;

-- Check the current Auth identity and refuse ambiguous or stale email mappings.
-- The agreed account lifecycle must prevent reassignment of an orphaned email.
CREATE FUNCTION mc_private.actor_account_id()
RETURNS integer LANGUAGE sql STABLE SECURITY INVOKER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT min(u.user_id)
    FROM auth.users au
    JOIN public.user_account u ON lower(u.email) = lower(au.email)
    WHERE au.id = auth.uid()
      AND lower(au.email) = lower(auth.jwt()->>'email')
      AND (
          SELECT count(*) FROM auth.users other_auth
          WHERE lower(other_auth.email) = lower(au.email)
      ) = 1
    HAVING count(*) = 1 AND min(u.user_id) = public.current_user_id();
$$;

CREATE FUNCTION public.get_mc_issue_context(p_appointment_id integer)
RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT jsonb_build_object(
        'patient_name', p.full_name,
        'doctor_name', d.full_name,
        'issue_date', (statement_timestamp() AT TIME ZONE 'Asia/Kuala_Lumpur')::date
    )
    FROM public.appointment a
    JOIN public.appointment_slot s ON s.slot_id = a.slot_id
    JOIN public.patient p ON p.patient_id = a.patient_id
    JOIN public.doctor d ON d.doctor_id = s.doctor_id
    JOIN public.user_account u ON u.user_id = d.user_id
    WHERE a.appointment_id = p_appointment_id
      AND a.booking_status = 'COMPLETED'
      AND u.user_id = mc_private.actor_account_id()
      AND u.role = 'DOCTOR' AND u.account_status = 'ACTIVE' AND d.is_active IS TRUE
      AND NULLIF(btrim(p.full_name), '') IS NOT NULL
      AND NULLIF(btrim(d.full_name), '') IS NOT NULL;
$$;

CREATE FUNCTION public.issue_medical_certificate(p_appointment_id integer, p_leave_days integer)
RETURNS public.medical_certificate LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    v_actor integer := mc_private.actor_account_id();
    v_now timestamptz := statement_timestamp();
    v_today date := (v_now AT TIME ZONE 'Asia/Kuala_Lumpur')::date;
    v_patient_id integer;
    v_doctor_id integer;
    v_mc public.medical_certificate%ROWTYPE;
BEGIN
    SELECT a.patient_id, d.doctor_id
      INTO v_patient_id, v_doctor_id
    FROM public.appointment a
    JOIN public.appointment_slot s ON s.slot_id = a.slot_id
    JOIN public.patient p ON p.patient_id = a.patient_id
    JOIN public.doctor d ON d.doctor_id = s.doctor_id
    JOIN public.user_account u ON u.user_id = d.user_id
    WHERE a.appointment_id = p_appointment_id
      AND a.booking_status = 'COMPLETED'
      AND u.user_id = v_actor
      AND u.role = 'DOCTOR' AND u.account_status = 'ACTIVE' AND d.is_active IS TRUE
      AND NULLIF(btrim(p.full_name), '') IS NOT NULL
      AND NULLIF(btrim(d.full_name), '') IS NOT NULL
    FOR SHARE OF a, s, p, d, u;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Appointment unavailable for MC issuance' USING ERRCODE = '42501';
    END IF;
    -- Keep the return-to-work date representable in the Android four-digit UI.
    IF p_leave_days IS NULL OR p_leave_days <= 0
       OR p_leave_days > DATE '9999-12-31' - v_today THEN
        RAISE EXCEPTION 'Invalid number of medical leave days' USING ERRCODE = '22023';
    END IF;

    -- Use the same server instant for the UTC timestamp and Malaysian start date.
    INSERT INTO public.medical_certificate (
        appointment_id, patient_id, doctor_id, start_date, end_date, issued_at
    ) VALUES (
        p_appointment_id, v_patient_id, v_doctor_id, v_today,
        v_today + (p_leave_days - 1), v_now AT TIME ZONE 'UTC'
    )
    ON CONFLICT (appointment_id) DO NOTHING
    RETURNING * INTO v_mc;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'An MC already exists for this appointment' USING ERRCODE = '23505';
    END IF;

    RETURN v_mc;
END;
$$;

CREATE FUNCTION mc_private.readable_mc(p_appointment_id integer)
RETURNS SETOF public.medical_certificate
LANGUAGE sql STABLE SECURITY INVOKER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT mc.*
    FROM public.medical_certificate mc
    JOIN public.patient p ON p.patient_id = mc.patient_id
    JOIN public.doctor d ON d.doctor_id = mc.doctor_id
    JOIN public.user_account actor ON actor.user_id = mc_private.actor_account_id()
    WHERE mc.appointment_id = p_appointment_id
      AND actor.account_status = 'ACTIVE'
      AND (
          (actor.role = 'PATIENT' AND p.user_id = actor.user_id)
          OR (
              actor.role = 'DOCTOR' AND d.user_id = actor.user_id AND d.is_active IS TRUE
              AND EXISTS (
                  SELECT 1 FROM public.appointment a
                  JOIN public.appointment_slot s ON s.slot_id = a.slot_id
                  WHERE a.appointment_id = mc.appointment_id AND a.patient_id = mc.patient_id
                    AND a.booking_status = 'COMPLETED' AND s.doctor_id = mc.doctor_id
              )
          )
      );
$$;

CREATE FUNCTION public.get_medical_certificate(p_appointment_id integer)
RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT jsonb_build_object(
        'mc_id', mc.mc_id,
        'appointment_id', mc.appointment_id,
        'patient_name', p.full_name,
        'doctor_name', d.full_name,
        'issue_date', ((mc.issued_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Kuala_Lumpur')::date,
        'start_date', mc.start_date,
        'end_date', mc.end_date
    )
    FROM mc_private.readable_mc(p_appointment_id) mc
    JOIN public.patient p ON p.patient_id = mc.patient_id
    JOIN public.doctor d ON d.doctor_id = mc.doctor_id;
$$;

REVOKE ALL ON FUNCTION mc_private.actor_account_id(), mc_private.readable_mc(integer),
    public.get_mc_issue_context(integer), public.issue_medical_certificate(integer, integer),
    public.get_medical_certificate(integer)
    FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_mc_issue_context(integer),
    public.issue_medical_certificate(integer, integer), public.get_medical_certificate(integer) TO authenticated;

DO $$
DECLARE
    v_role text;
    v_function text;
    v_table text;
BEGIN
    FOREACH v_role IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF has_schema_privilege(v_role, 'mc_private', 'USAGE, CREATE')
           OR has_sequence_privilege(
               v_role, 'public.medical_certificate_mc_id_seq', 'USAGE, SELECT, UPDATE'
           ) THEN
            RAISE EXCEPTION 'Unexpected private schema or sequence access for %', v_role;
        END IF;
        FOREACH v_table IN ARRAY ARRAY[
            'public.medical_certificate'
        ] LOOP
            IF has_table_privilege(
                   v_role, v_table, 'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER'
               ) OR has_any_column_privilege(v_role, v_table, 'SELECT, INSERT, UPDATE, REFERENCES') THEN
                RAISE EXCEPTION 'Unexpected effective table access for % on %', v_role, v_table;
            END IF;
            IF current_setting('server_version_num')::integer >= 170000 THEN
                IF has_table_privilege(v_role, v_table, 'MAINTAIN') THEN
                    RAISE EXCEPTION 'Unexpected MAINTAIN privilege for % on %', v_role, v_table;
                END IF;
            END IF;
        END LOOP;
        FOREACH v_function IN ARRAY ARRAY[
            'mc_private.actor_account_id()', 'mc_private.readable_mc(integer)'
        ] LOOP
            IF has_function_privilege(v_role, v_function::regprocedure, 'EXECUTE') THEN
                RAISE EXCEPTION 'Unexpected private function access for %', v_role;
            END IF;
        END LOOP;
        FOREACH v_function IN ARRAY ARRAY[
            'public.get_mc_issue_context(integer)', 'public.issue_medical_certificate(integer,integer)',
            'public.get_medical_certificate(integer)'
        ] LOOP
            IF has_function_privilege(v_role, v_function::regprocedure, 'EXECUTE')
               IS DISTINCT FROM (v_role = 'authenticated') THEN
                RAISE EXCEPTION 'Unexpected RPC privileges for % on %', v_role, v_function;
            END IF;
        END LOOP;
    END LOOP;
END;
$$;

COMMIT;
