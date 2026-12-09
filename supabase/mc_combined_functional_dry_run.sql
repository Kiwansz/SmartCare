-- STAGING ONLY. Run the entire script in one database session.
-- Applies shared security and MC RPCs temporarily, then runs the fictional fixtures.
-- No appointment or attendance records are changed. The complete_visit test is pending.
BEGIN;

-- 01: Shared security prerequisite. Obtain Account, Appointment and Attendance approval.
-- Staging first. Existing account/patient read, signup and profile policies remain in place.
-- Before Phase 1 goes live, the Attendance owner must separately fix and test complete_visit
-- for an active assigned doctor. The deployed function body is not in this repository.
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF current_user <> 'postgres' THEN
        RAISE EXCEPTION 'Use the approved postgres migration owner';
    END IF;
    IF EXISTS (
        SELECT 1 FROM pg_catalog.pg_class
        WHERE oid IN ('public.user_account'::regclass, 'public.patient'::regclass)
          AND NOT relrowsecurity
    ) OR EXISTS (
        SELECT 1 FROM pg_catalog.pg_policies
        WHERE schemaname = 'public' AND tablename = 'doctor'
    ) THEN
        RAISE EXCEPTION 'Unexpected shared policies; review before changing grants';
    END IF;
END;
$$;

DO $$
DECLARE
    v_table text;
    v_columns text;
BEGIN
    FOREACH v_table IN ARRAY ARRAY[
        'doctor', 'user_account', 'patient', 'appointment', 'appointment_slot'
    ] LOOP
        SELECT string_agg(format('%I', attname), ', ' ORDER BY attnum)
          INTO v_columns
          FROM pg_catalog.pg_attribute
         WHERE attrelid = to_regclass(format('public.%I', v_table))
           AND attnum > 0 AND NOT attisdropped;

        EXECUTE format(
            'REVOKE INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER
             ON TABLE public.%I FROM PUBLIC, anon, authenticated', v_table
        );
        -- MAINTAIN was introduced in PostgreSQL 17.
        IF current_setting('server_version_num')::integer >= 170000 THEN
            EXECUTE format(
                'REVOKE MAINTAIN ON TABLE public.%I FROM PUBLIC, anon, authenticated',
                v_table
            );
        END IF;
        EXECUTE format(
            'REVOKE INSERT (%1$s), UPDATE (%1$s), REFERENCES (%1$s)
             ON TABLE public.%2$I FROM PUBLIC, anon, authenticated', v_columns, v_table
        );
        IF v_table = 'doctor' THEN
            EXECUTE format('REVOKE SELECT (%s) ON TABLE public.doctor FROM PUBLIC, anon', v_columns);
        END IF;
    END LOOP;
END;
$$;

REVOKE SELECT ON public.doctor FROM PUBLIC, anon;
ALTER TABLE public.doctor ENABLE ROW LEVEL SECURITY;
GRANT SELECT ON public.doctor TO authenticated;
CREATE POLICY mc_phase1_doctor_directory_read ON public.doctor
    FOR SELECT TO authenticated USING ((SELECT auth.uid()) IS NOT NULL);

GRANT INSERT (email, ic_number, phone_number, role)
    ON public.user_account TO authenticated;
CREATE POLICY mc_phase1_patient_signup_guard ON public.user_account
    AS RESTRICTIVE FOR INSERT TO authenticated
    WITH CHECK (
        (SELECT auth.uid()) IS NOT NULL
        AND lower(email) = lower((SELECT auth.jwt())->>'email')
        AND role = 'PATIENT' AND account_status = 'ACTIVE'
        AND must_change_password IS FALSE
    );

GRANT INSERT (user_id, full_name, date_of_birth, gender), UPDATE (gender)
    ON public.patient TO authenticated;

CREATE POLICY mc_phase1_patient_profile_insert_guard ON public.patient
    AS RESTRICTIVE FOR INSERT TO authenticated
    WITH CHECK (
        (SELECT auth.uid()) IS NOT NULL
        AND (SELECT public.current_role_name()) = 'PATIENT'
        AND user_id = (SELECT public.current_user_id())
        AND EXISTS (
            SELECT 1 FROM public.user_account u
            WHERE u.user_id = patient.user_id AND u.account_status = 'ACTIVE'
        )
    );

CREATE POLICY mc_phase1_patient_gender_update_guard ON public.patient
    AS RESTRICTIVE FOR UPDATE TO authenticated
    USING (
        (SELECT auth.uid()) IS NOT NULL
        AND (SELECT public.current_role_name()) = 'PATIENT'
        AND user_id = (SELECT public.current_user_id())
        AND EXISTS (
            SELECT 1 FROM public.user_account u
            WHERE u.user_id = patient.user_id AND u.account_status = 'ACTIVE'
        )
    )
    WITH CHECK (
        (SELECT auth.uid()) IS NOT NULL
        AND (SELECT public.current_role_name()) = 'PATIENT'
        AND user_id = (SELECT public.current_user_id())
        AND EXISTS (
            SELECT 1 FROM public.user_account u
            WHERE u.user_id = patient.user_id AND u.account_status = 'ACTIVE'
        )
    );

DO $$
DECLARE
    v_role text;
    v_table text;
    v_column text;
    v_relation regclass;
BEGIN
    FOREACH v_role IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        FOREACH v_table IN ARRAY ARRAY[
            'doctor', 'user_account', 'patient', 'appointment', 'appointment_slot'
        ] LOOP
            v_relation := to_regclass(format('public.%I', v_table));
            IF has_table_privilege(
                   v_role, v_relation, 'INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER'
               ) OR has_any_column_privilege(v_role, v_relation, 'REFERENCES') THEN
                RAISE EXCEPTION 'Unexpected direct or inherited grants for % on %', v_role, v_table;
            END IF;
            IF current_setting('server_version_num')::integer >= 170000 THEN
                IF has_table_privilege(v_role, v_relation, 'MAINTAIN') THEN
                    RAISE EXCEPTION 'Unexpected effective MAINTAIN privilege for % on %',
                        v_role, v_table;
                END IF;
            END IF;

            FOR v_column IN
                SELECT attname FROM pg_catalog.pg_attribute
                WHERE attrelid = v_relation AND attnum > 0 AND NOT attisdropped
            LOOP
                IF has_column_privilege(v_role, v_relation, v_column, 'INSERT')
                   AND NOT (v_role = 'authenticated' AND (
                       (v_table = 'user_account'
                        AND v_column IN ('email', 'ic_number', 'phone_number', 'role'))
                       OR (v_table = 'patient'
                           AND v_column IN ('user_id', 'full_name', 'date_of_birth', 'gender'))
                   )) THEN
                    RAISE EXCEPTION 'Unexpected INSERT for % on %.%', v_role, v_table, v_column;
                END IF;
                IF has_column_privilege(v_role, v_relation, v_column, 'UPDATE')
                   AND NOT (v_role = 'authenticated' AND v_table = 'patient' AND v_column = 'gender') THEN
                    RAISE EXCEPTION 'Unexpected UPDATE for % on %.%', v_role, v_table, v_column;
                END IF;
            END LOOP;
        END LOOP;
    END LOOP;
    IF has_any_column_privilege('anon', 'public.doctor', 'SELECT') THEN
        RAISE EXCEPTION 'Anonymous doctor directory access survives';
    END IF;
END;
$$;

-- 03: Academic MC RPCs. Apply after 01 and the teammate-authorized
-- complete_visit assignment fix. Do not expose mc_private through PostgREST.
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

-- STAGING ONLY. Uses the existing fictional SmartCare fixtures.
-- The complete_visit functional test is pending until attendance fixtures exist.
-- Fixture writes and the transactional sequence restart are rolled back.
SET LOCAL lock_timeout = '5s';

-- Lock in normal write order. RESTART is transactional on supported Supabase
-- PostgreSQL versions, so this test leaves no consumed shared sequence values.
LOCK TABLE public.medical_certificate IN ACCESS EXCLUSIVE MODE;
DO $$
DECLARE
    v_next bigint;
BEGIN
    SELECT coalesce(max(mc_id)::bigint, 0) + 1 INTO v_next
    FROM public.medical_certificate;
    EXECUTE format('ALTER SEQUENCE public.medical_certificate_mc_id_seq RESTART WITH %s', v_next);
END;
$$;


-- Resolve JWT fixtures as the owner before SET ROLE. Do not print identities.
DO $$
DECLARE
    v_actors jsonb;
    v_actor_count integer;
    v_unique_auth_count integer;
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM public.appointment a
        JOIN public.appointment_slot s ON s.slot_id = a.slot_id
        JOIN public.doctor d ON d.doctor_id = s.doctor_id
        JOIN public.patient p ON p.patient_id = a.patient_id
        WHERE a.appointment_id = 1 AND a.booking_status = 'COMPLETED'
          AND d.doctor_id = 1 AND d.user_id = 14 AND d.is_active IS TRUE
          AND p.user_id = 1
    ) THEN
        RAISE EXCEPTION 'Completed appointment 1 does not match the supplied fixture';
    END IF;

    WITH expected(actor, user_id, app_role) AS (
        VALUES ('assigned', 14, 'DOCTOR'), ('unassigned', 20, 'DOCTOR'),
               ('owner', 1, 'PATIENT'), ('other_patient', 4, 'PATIENT'),
               ('nurse', 13, 'STAFF'), ('receptionist', 15, 'STAFF'),
               ('admin', 12, 'ADMIN')
        UNION ALL
        -- Use appointment 5's own doctor so this tests status independently
        -- of doctor assignment even if the two visits have different doctors.
        SELECT 'non_completed_assigned', d.user_id, 'DOCTOR'
        FROM public.appointment a
        JOIN public.appointment_slot s ON s.slot_id = a.slot_id
        JOIN public.doctor d ON d.doctor_id = s.doctor_id
        JOIN public.patient p ON p.patient_id = a.patient_id
        WHERE a.appointment_id = 5 AND a.booking_status <> 'COMPLETED'
          AND d.is_active IS TRUE
          AND NULLIF(btrim(d.full_name), '') IS NOT NULL
          AND NULLIF(btrim(p.full_name), '') IS NOT NULL
    ), matches AS (
        SELECT e.actor, au.id, au.email
        FROM expected e
        JOIN public.user_account u ON u.user_id = e.user_id
        JOIN auth.users au ON lower(au.email) = lower(u.email)
        WHERE u.role::text = e.app_role AND u.account_status = 'ACTIVE'
          AND (SELECT count(*) FROM public.user_account other_account
               WHERE lower(other_account.email) = lower(u.email)) = 1
    )
    SELECT jsonb_object_agg(actor, jsonb_build_array(id, email)),
           count(*), count(DISTINCT actor)
      INTO v_actors, v_actor_count, v_unique_auth_count
    FROM matches;

    IF v_actor_count <> 8 OR v_unique_auth_count <> 8 THEN
        RAISE EXCEPTION 'Expected one active Auth mapping per role and an eligible doctor fixture for appointment 5';
    END IF;

    PERFORM set_config('smartcare_mc_test.fixtures', jsonb_build_object(
        'completed', 1, 'non_completed', 5, 'assigned_doctor_id', 1, 'actors', v_actors
    )::text, true);

    RAISE NOTICE 'PENDING: complete_visit functional test. Selected appointments have no matching clinic_attendance rows.';
END;
$$;

DO $$
DECLARE
    cfg jsonb := current_setting('smartcare_mc_test.fixtures')::jsonb;
    v_role text;
    v_table text;
BEGIN
    IF EXISTS (
        SELECT 1 FROM public.medical_certificate
        WHERE appointment_id = (cfg->>'completed')::int
    ) THEN
        RAISE EXCEPTION 'Use a fresh fictional completed visit without an MC';
    END IF;

    FOREACH v_role IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        FOREACH v_table IN ARRAY ARRAY[
            'public.doctor', 'public.user_account', 'public.patient',
            'public.appointment', 'public.appointment_slot', 'public.medical_certificate'
        ] LOOP
            IF has_table_privilege(v_role, v_table, 'TRUNCATE') THEN
                RAISE EXCEPTION 'TRUNCATE remains available to % on %', v_role, v_table;
            END IF;
        END LOOP;
    END LOOP;
    IF has_function_privilege('anon', 'public.get_mc_issue_context(integer)', 'EXECUTE')
       OR has_function_privilege('anon', 'public.issue_medical_certificate(integer,integer)', 'EXECUTE')
       OR has_function_privilege('anon', 'public.get_medical_certificate(integer)', 'EXECUTE')
       OR has_any_column_privilege('authenticated', 'public.medical_certificate', 'SELECT, INSERT, UPDATE')
       OR has_schema_privilege('authenticated', 'mc_private', 'USAGE')
       OR has_column_privilege('authenticated', 'public.doctor', 'user_id', 'UPDATE')
       OR has_column_privilege('authenticated', 'public.user_account', 'role', 'UPDATE')
       OR has_column_privilege('authenticated', 'public.patient', 'user_id', 'UPDATE')
       OR has_column_privilege('authenticated', 'public.appointment', 'booking_status', 'UPDATE')
       OR has_column_privilege('authenticated', 'public.appointment_slot', 'doctor_id', 'UPDATE') THEN
        RAISE EXCEPTION 'Protected privileges or anonymous RPC access survived';
    END IF;
END;
$$;

SET LOCAL ROLE authenticated;

DO $$
DECLARE
    cfg jsonb := current_setting('smartcare_mc_test.fixtures')::jsonb;
    appt integer := (cfg->>'completed')::integer;
    v_non_completed integer := (cfg->>'non_completed')::integer;
    v_case text;
    v_actor jsonb;
    v_context jsonb;
    v_metadata jsonb;
    v_mc public.medical_certificate;
    v_day date := (statement_timestamp() AT TIME ZONE 'Asia/Kuala_Lumpur')::date;
    v_days integer;
BEGIN
    v_actor := cfg->'actors'->'non_completed_assigned';
    PERFORM set_config('request.jwt.claim.sub', v_actor->>0, true);
    PERFORM set_config('request.jwt.claims', jsonb_build_object(
        'sub', v_actor->>0, 'email', v_actor->>1, 'role', 'authenticated'
    )::text, true);

    IF public.get_mc_issue_context(v_non_completed) IS NOT NULL THEN
        RAISE EXCEPTION 'Non-completed appointment returned an issue context';
    END IF;
    BEGIN
        PERFORM public.issue_medical_certificate(v_non_completed, 2);
        RAISE EXCEPTION 'Non-completed appointment permitted MC issuance';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;


    FOREACH v_case IN ARRAY ARRAY[
        'assigned', 'unassigned', 'owner', 'other_patient', 'nurse', 'receptionist', 'admin'
    ] LOOP
        v_actor := cfg->'actors'->v_case;
        PERFORM set_config('request.jwt.claim.sub', v_actor->>0, true);
        PERFORM set_config('request.jwt.claims', jsonb_build_object(
            'sub', v_actor->>0, 'email', v_actor->>1, 'role', 'authenticated'
        )::text, true);

        v_context := public.get_mc_issue_context(appt);
        IF v_case = 'assigned' THEN
            IF v_context IS NULL OR (v_context->>'issue_date')::date IS DISTINCT FROM v_day
               OR NULLIF(btrim(v_context->>'patient_name'), '') IS NULL
               OR NULLIF(btrim(v_context->>'doctor_name'), '') IS NULL THEN
                RAISE EXCEPTION 'Invalid issue context';
            END IF;
            FOREACH v_days IN ARRAY ARRAY[NULL::integer, 0, -1, 2147483647] LOOP
                BEGIN
                    PERFORM public.issue_medical_certificate(appt, v_days);
                    RAISE EXCEPTION 'Invalid leave days accepted: %', v_days;
                EXCEPTION WHEN invalid_parameter_value THEN NULL;
                END;
            END LOOP;

            v_mc := public.issue_medical_certificate(appt, 2);
            IF v_mc.mc_id IS NULL OR v_mc.start_date IS DISTINCT FROM v_day
               OR v_mc.end_date IS DISTINCT FROM v_day + 1
               OR v_mc.issued_at IS DISTINCT FROM (statement_timestamp() AT TIME ZONE 'UTC') THEN
                RAISE EXCEPTION 'Unexpected MC dates or ID';
            END IF;
            BEGIN
                PERFORM public.issue_medical_certificate(appt, 2);
                RAISE EXCEPTION 'Duplicate certificate accepted';
            EXCEPTION WHEN unique_violation THEN NULL;
            END;
        ELSE
            IF v_context IS NOT NULL THEN
                RAISE EXCEPTION 'Unexpected issue context for %', v_case;
            END IF;
            BEGIN
                PERFORM public.issue_medical_certificate(appt, 2);
                RAISE EXCEPTION 'Unauthorized issuer: %', v_case;
            EXCEPTION WHEN insufficient_privilege THEN NULL;
            END;
        END IF;

        v_metadata := public.get_medical_certificate(appt);
        IF v_case IN ('assigned', 'owner') THEN
            IF v_metadata IS NULL
               OR (v_metadata->>'mc_id')::integer IS DISTINCT FROM v_mc.mc_id
               OR (v_metadata->>'appointment_id')::integer IS DISTINCT FROM appt
               OR (v_metadata->>'issue_date')::date IS DISTINCT FROM v_day
               OR (v_metadata->>'start_date')::date IS DISTINCT FROM v_day
               OR (v_metadata->>'end_date')::date IS DISTINCT FROM v_day + 1 THEN
                RAISE EXCEPTION 'Unexpected saved certificate for %', v_case;
            END IF;
        ELSIF v_metadata IS NOT NULL THEN
            RAISE EXCEPTION 'Unauthorized certificate returned for %', v_case;
        END IF;
    END LOOP;
END;
$$;

RESET ROLE;

DO $$
DECLARE
    cfg jsonb := current_setting('smartcare_mc_test.fixtures')::jsonb;
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.medical_certificate mc
        JOIN public.appointment a ON a.appointment_id = mc.appointment_id
        WHERE mc.appointment_id = (cfg->>'completed')::int
          AND mc.doctor_id = (cfg->>'assigned_doctor_id')::int
          AND mc.patient_id = a.patient_id
    ) THEN
        RAISE EXCEPTION 'MC ownership differs from the authorized appointment';
    END IF;
END;
$$;


-- Also run signed-in Android/API regression tests for signup, gender edits,
-- doctor listing, booking and rescheduling. The complete_visit functional test
-- remains pending. Test two concurrent issuance requests on a fresh
-- fixture, inactive actors, and anonymous calls through the real staging API.

ROLLBACK;
