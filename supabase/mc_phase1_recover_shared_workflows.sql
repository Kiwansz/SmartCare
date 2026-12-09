-- Optional recovery after the fail-closed shared rollback.
-- Restore only the Android signup and gender-edit grants, plus their guards.
-- Run as postgres after confirming the existing account/profile policies.
BEGIN;
SET LOCAL lock_timeout = '5s';
DO $$
BEGIN
    IF current_user <> 'postgres' OR EXISTS (
        SELECT 1 FROM pg_catalog.pg_class
        WHERE oid IN ('public.user_account'::regclass, 'public.patient'::regclass, 'public.doctor'::regclass)
          AND NOT relrowsecurity
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_policies WHERE schemaname = 'public'
          AND tablename = 'doctor' AND policyname = 'mc_phase1_doctor_directory_read'
    ) THEN
        RAISE EXCEPTION 'Shared security prerequisites are missing';
    END IF;
END;
$$;

DROP POLICY IF EXISTS mc_phase1_patient_signup_guard ON public.user_account;
DROP POLICY IF EXISTS mc_phase1_patient_profile_insert_guard ON public.patient;
DROP POLICY IF EXISTS mc_phase1_patient_gender_update_guard ON public.patient;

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
