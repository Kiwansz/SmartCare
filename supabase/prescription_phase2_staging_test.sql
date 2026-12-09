-- STAGING ONLY, after migration. Run as postgres, with existing fictional fixtures.
-- Writes, temporary test constraint and sequence restarts are rolled back.
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $$
DECLARE
    assigned integer;
    unassigned integer := 20;
    patient_account integer;
    incomplete_doctor integer;
    actor integer;
    claim jsonb;
    t regclass;
    seq text;
    k text;
    next_id bigint;
BEGIN
    SELECT d.user_id, p.user_id INTO STRICT assigned, patient_account FROM public.appointment a
    JOIN public.appointment_slot s USING (slot_id) JOIN public.doctor d USING (doctor_id)
    JOIN public.patient p USING (patient_id)
    WHERE a.appointment_id = 1 AND a.booking_status = 'COMPLETED' AND d.is_active;
    SELECT d.user_id INTO STRICT incomplete_doctor FROM public.appointment a
    JOIN public.appointment_slot s USING (slot_id) JOIN public.doctor d USING (doctor_id)
    WHERE a.appointment_id = 5 AND a.booking_status <> 'COMPLETED' AND d.is_active;
    IF assigned <> 14 OR patient_account <> 1 OR unassigned = assigned
       OR NOT EXISTS (SELECT FROM public.doctor WHERE user_id = unassigned AND is_active)
       OR EXISTS (SELECT FROM public.prescription WHERE appointment_id IN (1,5)) THEN
        RAISE EXCEPTION 'Expected the known fictional fixtures and no existing prescriptions on visits 1 and 5';
    END IF;

    FOREACH actor IN ARRAY ARRAY[assigned, unassigned, patient_account, incomplete_doctor] LOOP
        SELECT jsonb_build_object('sub', au.id, 'email', au.email, 'role', 'authenticated')
        INTO STRICT claim FROM auth.users au JOIN public.user_account u ON lower(u.email) = lower(au.email)
        WHERE u.user_id = actor AND u.account_status = 'ACTIVE'
          AND u.role::text = CASE WHEN actor = patient_account THEN 'PATIENT' ELSE 'DOCTOR' END;
        PERFORM set_config('smartcare_rx.actor_' || actor, claim::text, true);
    END LOOP;
    PERFORM set_config('smartcare_rx.incomplete_doctor', incomplete_doctor::text, true);

    FOREACH t IN ARRAY ARRAY['public.prescription'::regclass,'public.prescription_item'::regclass] LOOP
        IF NOT (SELECT relrowsecurity FROM pg_class WHERE oid = t) THEN RAISE EXCEPTION 'RLS disabled on %', t; END IF;
        EXECUTE format('LOCK TABLE %s IN ACCESS EXCLUSIVE MODE', t);
        k := CASE WHEN t = 'public.prescription'::regclass THEN 'prescription_id' ELSE 'item_id' END;
        seq := pg_get_serial_sequence(t::text,k);
        EXECUTE format('SELECT coalesce(max(%I)::bigint,0)+1 FROM %s', k, t) INTO next_id;
        EXECUTE format('ALTER SEQUENCE %s RESTART WITH %s', seq::regclass, next_id);
    END LOOP;
END;
$$;

-- Force a real database rejection on the second insert after the first item was inserted.
ALTER TABLE public.prescription_item ADD CONSTRAINT rx_staging_reject_item
    CHECK (medicine_name <> 'Fixture reject this item') NOT VALID;

SET LOCAL ROLE anon;
DO $$
BEGIN
    BEGIN
        PERFORM public.list_prescription_appointments();
        RAISE EXCEPTION 'Anonymous execution unexpectedly succeeded';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;
END;
$$;
RESET ROLE;

SET LOCAL ROLE authenticated;
DO $$
DECLARE
    fixed jsonb := '{"medicine_name":"Fixture fixed","dose_value":"1","dose_unit":"test unit","frequency_code":"OD","duration_type":"FIXED","duration_days":2}';
    prn jsonb := '{"medicine_name":"Fixture PRN","dose_value":"1","dose_unit":"test unit","frequency_code":"PRN","duration_type":"AS_NEEDED","prn_indication":"Fixture indication","prn_interval_minutes":60,"prn_max_daily_dose":"2","prn_limit":"Fixture review"}';
    single_dose jsonb := '{"medicine_name":"Fixture single","dose_value":"1","dose_unit":"test unit","frequency_code":"STAT","duration_type":"SINGLE"}';
    until_review jsonb := '{"medicine_name":"Fixture review","dose_value":"1","dose_unit":"test unit","frequency_code":"ON","duration_type":"UNTIL_REVIEW"}';
    actor integer;
    saved jsonb;
BEGIN
    FOREACH actor IN ARRAY ARRAY[20,1] LOOP
        PERFORM set_config('request.jwt.claims', current_setting('smartcare_rx.actor_' || actor), true);
        IF public.get_visit_prescription(1) IS NOT NULL OR EXISTS (
            SELECT FROM jsonb_array_elements(public.list_prescription_appointments()) e WHERE (e->>'appointment_id')::int = 1
        ) THEN RAISE EXCEPTION 'Unauthorized visit disclosure for fixture %', actor; END IF;
        BEGIN
            PERFORM public.issue_visit_prescription(1, jsonb_build_array(fixed));
            RAISE EXCEPTION 'Unauthorized issuance succeeded for fixture %', actor;
        EXCEPTION WHEN insufficient_privilege THEN NULL;
        END;
    END LOOP;
    PERFORM set_config('request.jwt.claims',
        current_setting('smartcare_rx.actor_' || current_setting('smartcare_rx.incomplete_doctor')), true);
    BEGIN
        PERFORM public.issue_visit_prescription(5, jsonb_build_array(fixed));
        RAISE EXCEPTION 'Non-completed visit was accepted';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;
    PERFORM set_config('request.jwt.claims', current_setting('smartcare_rx.actor_14'), true);
    IF NOT EXISTS (
        SELECT FROM jsonb_array_elements(public.list_prescription_appointments()) e
        WHERE (e->>'appointment_id')::int = 1 AND (e->>'has_prescription')::boolean IS FALSE
    ) THEN RAISE EXCEPTION 'Assigned visit missing from list'; END IF;

    BEGIN
        PERFORM public.issue_visit_prescription(1, jsonb_build_array(fixed, prn - 'prn_max_daily_dose'));
        RAISE EXCEPTION 'Incomplete PRN accepted';
    EXCEPTION WHEN invalid_parameter_value THEN NULL;
    END;
    BEGIN
        PERFORM public.issue_visit_prescription(1, jsonb_build_array(fixed, fixed || '{"dose_value":"0"}'));
        RAISE EXCEPTION 'Zero dose accepted';
    EXCEPTION WHEN invalid_parameter_value THEN NULL;
    END;
    BEGIN
        PERFORM public.issue_visit_prescription(1, jsonb_build_array(fixed,
            fixed || '{"medicine_name":"Fixture reject this item"}'));
        RAISE EXCEPTION 'Database rejection was not reached';
    EXCEPTION WHEN check_violation THEN
        IF SQLERRM NOT LIKE '%rx_staging_reject_item%' THEN RAISE; END IF;
    END;
    IF public.get_visit_prescription(1) IS NOT NULL THEN RAISE EXCEPTION 'Failed issue left a parent record'; END IF;

    saved := public.issue_visit_prescription(1, jsonb_build_array(fixed, prn, single_dose, until_review));
    IF jsonb_array_length(saved->'items') IS DISTINCT FROM 4
       OR saved IS DISTINCT FROM public.get_visit_prescription(1)
       OR (saved->'items'->0->>'duration_days')::int IS DISTINCT FROM 2
       OR saved->'items'->1->>'duration_type' IS DISTINCT FROM 'AS_NEEDED'
       OR (saved->'items'->1->>'prn_interval_minutes')::int IS DISTINCT FROM 60
       OR saved->'items'->2->>'duration_type' IS DISTINCT FROM 'SINGLE'
       OR saved->'items'->3->>'duration_type' IS DISTINCT FROM 'UNTIL_REVIEW'
       OR saved->'items'->3->>'duration_days' IS NOT NULL THEN
        RAISE EXCEPTION 'Issued prescription did not round-trip';
    END IF;
    BEGIN
        PERFORM public.issue_visit_prescription(1, jsonb_build_array(fixed));
        RAISE EXCEPTION 'Duplicate issuance succeeded';
    EXCEPTION WHEN unique_violation THEN NULL;
    END;
    PERFORM set_config('request.jwt.claims', current_setting('smartcare_rx.actor_20'), true);
    IF public.get_visit_prescription(1) IS NOT NULL THEN RAISE EXCEPTION 'Another doctor could read issued items'; END IF;
END;
$$;
RESET ROLE;

DO $$
BEGIN
    IF (SELECT count(*) FROM public.prescription WHERE appointment_id = 1 AND doctor_id = 1) <> 1
       OR (SELECT count(*) FROM public.prescription_item i JOIN public.prescription p USING (prescription_id)
           WHERE p.appointment_id = 1) <> 4
       OR EXISTS (SELECT FROM public.prescription_item WHERE medicine_name = 'Fixture reject this item') THEN
        RAISE EXCEPTION 'Fixture integrity check failed';
    END IF;
    RAISE NOTICE 'Prescription authorization, validation, atomicity and duplicate checks passed; rolling back.';
END;
$$;
ROLLBACK;
