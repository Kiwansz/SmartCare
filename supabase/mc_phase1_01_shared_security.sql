-- 01: Shared security prerequisite. Obtain Account, Appointment and Attendance approval.
-- Staging first. Existing account/patient read, signup and profile policies remain in place.
-- Before Phase 1 goes live, the Attendance owner must separately fix and test complete_visit
-- for an active assigned doctor. The deployed function body is not in this repository.
BEGIN;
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
COMMIT;
