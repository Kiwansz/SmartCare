-- STAGING ONLY. Uses the existing fictional SmartCare fixtures.
-- The complete_visit functional test is pending until attendance fixtures exist.
-- Fixture writes and the transactional sequence restart are rolled back.
BEGIN;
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

ROLLBACK;

-- Also run signed-in Android/API regression tests for signup, gender edits,
-- doctor listing, booking and rescheduling. The complete_visit functional test
-- remains pending. Test two concurrent issuance requests on a fresh
-- fixture, inactive actors, and anonymous calls through the real staging API.
