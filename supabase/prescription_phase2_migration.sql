-- Apply only after reviewing prescription_phase2_preflight.sql and staging results.
-- Requires the deployed shared security and MC identity helper. No shared objects are changed.
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF current_user <> 'postgres'
       OR NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = current_user AND rolbypassrls)
       OR pg_has_role('anon', current_user, 'MEMBER')
       OR pg_has_role('authenticated', current_user, 'MEMBER') THEN
        RAISE EXCEPTION 'Use the protected postgres owner';
    END IF;
    IF to_regprocedure('mc_private.actor_account_id()') IS NULL
       OR NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = 'public'
           AND tablename = 'doctor' AND policyname = 'mc_phase1_doctor_directory_read') THEN
        RAISE EXCEPTION 'Verified shared security and MC identity helper are required';
    END IF;
    IF EXISTS (
        SELECT FROM unnest(ARRAY['anon','authenticated']) AS roles(actor)
        CROSS JOIN (VALUES ('public.appointment','slot_id'), ('public.appointment','patient_id'),
            ('public.appointment','booking_status'), ('public.appointment_slot','doctor_id'),
            ('public.doctor','user_id'), ('public.doctor','is_active'),
            ('public.user_account','email'), ('public.user_account','role'), ('public.user_account','account_status')
        ) v(relation, column_name)
        WHERE has_column_privilege(roles.actor, v.relation, v.column_name, 'UPDATE')
    ) THEN RAISE EXCEPTION 'Client role can still change trusted assignment or identity columns'; END IF;
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns WHERE table_schema = 'public'
            AND table_name = 'appointment_slot' AND column_name = 'slot_start'
            AND data_type IN ('timestamp without time zone', 'timestamp with time zone')
    ) THEN RAISE EXCEPTION 'Verify slot_start type and Malaysia time convention'; END IF;
END;
$$;

LOCK TABLE public.prescription, public.prescription_item IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE
    t regclass;
    seq text;
    key_name text;
BEGIN
    IF EXISTS (
        SELECT FROM pg_depend d JOIN pg_rewrite r ON r.oid = d.objid AND d.classid = 'pg_rewrite'::regclass
        WHERE d.refclassid = 'pg_class'::regclass
          AND d.refobjid IN ('public.prescription'::regclass, 'public.prescription_item'::regclass)
    ) OR EXISTS (
        SELECT FROM pg_trigger WHERE NOT tgisinternal
          AND tgrelid IN ('public.prescription'::regclass, 'public.prescription_item'::regclass)
    ) THEN RAISE EXCEPTION 'Review existing prescription views or triggers before migrating'; END IF;

    IF NOT EXISTS (
        SELECT FROM pg_constraint c WHERE c.conrelid = 'public.prescription'::regclass
          AND c.contype IN ('u', 'p') AND NOT c.condeferrable
          AND c.conkey = ARRAY[(SELECT attnum FROM pg_attribute
              WHERE attrelid = c.conrelid AND attname = 'appointment_id')]
    ) THEN RAISE EXCEPTION 'Expected immediate unique appointment_id constraint'; END IF;
    IF NOT EXISTS (
        SELECT FROM information_schema.columns WHERE table_schema = 'public'
          AND table_name = 'prescription' AND column_name = 'prescribed_at'
          AND data_type = 'timestamp without time zone' AND is_nullable = 'NO'
    ) THEN RAISE EXCEPTION 'Verify prescribed_at type'; END IF;

    FOREACH t IN ARRAY ARRAY['public.prescription'::regclass, 'public.prescription_item'::regclass] LOOP
        key_name := CASE WHEN t = 'public.prescription'::regclass THEN 'prescription_id' ELSE 'item_id' END;
        seq := pg_get_serial_sequence(t::text, key_name);
        IF seq IS NULL THEN RAISE EXCEPTION 'Expected owned sequence on %', t; END IF;
        EXECUTE format('REVOKE ALL ON SEQUENCE %s FROM PUBLIC, anon, authenticated', seq::regclass);
    END LOOP;
END;
$$;

-- Columns are nullable for preexisting rows. Leave legacy dosage/frequency unchanged.
ALTER TABLE public.prescription_item
    ALTER COLUMN duration_days DROP NOT NULL,
    ADD COLUMN dose_value numeric(18,6),
    ADD COLUMN dose_unit text,
    ADD COLUMN frequency_code text,
    ADD COLUMN custom_frequency text,
    ADD COLUMN duration_type text,
    ADD COLUMN prn_indication text,
    ADD COLUMN prn_interval_minutes integer,
    ADD COLUMN prn_max_daily_dose numeric(18,6),
    ADD COLUMN prn_limit text;

CREATE SCHEMA rx_private AUTHORIZATION postgres;
REVOKE ALL ON SCHEMA rx_private FROM PUBLIC, anon, authenticated;

CREATE FUNCTION rx_private.doctor_id()
RETURNS integer LANGUAGE sql STABLE
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT min(d.doctor_id)
    FROM public.doctor d
    JOIN public.user_account u ON u.user_id = d.user_id
    WHERE u.user_id = mc_private.actor_account_id()
      AND u.role = 'DOCTOR' AND u.account_status = 'ACTIVE'
    HAVING count(*) = 1 AND bool_and(d.is_active IS TRUE);
$$;

CREATE FUNCTION rx_private.valid_item(i jsonb)
RETURNS boolean LANGUAGE plpgsql IMMUTABLE
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    f text := i->>'frequency_code';
    d text := i->>'duration_type';
    k text;
    value text;
BEGIN
    IF jsonb_typeof(i) IS DISTINCT FROM 'object' THEN RETURN false; END IF;
    IF (i - ARRAY['medicine_name', 'dose_value', 'dose_unit', 'frequency_code',
        'custom_frequency', 'duration_type', 'duration_days', 'instructions',
        'prn_indication', 'prn_interval_minutes', 'prn_max_daily_dose', 'prn_limit']) <> '{}'::jsonb THEN
        RETURN false;
    END IF;
    FOREACH k IN ARRAY ARRAY['medicine_name', 'dose_unit', 'frequency_code', 'duration_type',
        'custom_frequency', 'instructions', 'prn_indication', 'prn_limit',
        'dose_value', 'prn_max_daily_dose'] LOOP
        IF i->>k IS NOT NULL AND (
            jsonb_typeof(i->k) <> 'string' OR i->>k !~ '[^[:space:]]'
            OR length(i->>k) > CASE WHEN k = 'dose_unit' THEN 24 WHEN k = 'instructions' THEN 1000 ELSE 120 END
        ) THEN RETURN false; END IF;
    END LOOP;
    IF i->>'medicine_name' IS NULL OR i->>'dose_unit' IS NULL
       OR f IS NULL OR f NOT IN ('OD','BD','TDS','QID','ON','PRN','STAT','CUSTOM')
       OR d IS NULL OR d NOT IN ('FIXED','AS_NEEDED','SINGLE','UNTIL_REVIEW')
       OR (f = 'CUSTOM') <> (i->>'custom_frequency' IS NOT NULL)
       OR (f = 'STAT' AND d <> 'SINGLE')
       OR (d = 'SINGLE' AND f NOT IN ('STAT','CUSTOM'))
       OR (d = 'AS_NEEDED' AND f <> 'PRN') THEN RETURN false; END IF;

    FOREACH k IN ARRAY ARRAY['dose_value', 'prn_max_daily_dose'] LOOP
        value := i->>k;
        IF (k = 'dose_value' OR f = 'PRN') <> (value IS NOT NULL) THEN RETURN false; END IF;
        IF value IS NOT NULL THEN
            IF value !~ '^[0-9]{1,12}([.][0-9]{1,6})?$' THEN RETURN false; END IF;
            IF value::numeric <= 0 THEN RETURN false; END IF;
        END IF;
    END LOOP;
    FOREACH k IN ARRAY ARRAY['duration_days', 'prn_interval_minutes'] LOOP
        value := i->>k;
        IF (CASE WHEN k = 'duration_days' THEN d = 'FIXED' ELSE f = 'PRN' END)
           <> (value IS NOT NULL) THEN RETURN false; END IF;
        IF value IS NOT NULL THEN
            IF jsonb_typeof(i->k) <> 'number' OR value !~ '^[1-9][0-9]{0,9}$' THEN RETURN false; END IF;
            IF value::bigint > 2147483647 THEN RETURN false; END IF;
        END IF;
    END LOOP;
    IF (f = 'PRN') <> (i->>'prn_indication' IS NOT NULL)
       OR (f = 'PRN' AND d <> 'FIXED') <> (i->>'prn_limit' IS NOT NULL) THEN RETURN false; END IF;
    IF f = 'PRN' AND (i->>'prn_max_daily_dose')::numeric < (i->>'dose_value')::numeric THEN RETURN false; END IF;
    RETURN true;
END;
$$;

CREATE FUNCTION rx_private.document(p_id integer)
RETURNS jsonb LANGUAGE sql STABLE
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT jsonb_build_object('prescription_id', p.prescription_id, 'appointment_id', p.appointment_id,
        'items', coalesce((
            SELECT jsonb_agg(jsonb_build_object(
                'medicine_name', i.medicine_name, 'dosage', i.dosage, 'frequency', i.frequency,
                'dose_value', trim_scale(i.dose_value), 'dose_unit', i.dose_unit,
                'frequency_code', i.frequency_code, 'custom_frequency', i.custom_frequency,
                'duration_type', i.duration_type, 'duration_days', i.duration_days,
                'instructions', i.instructions, 'prn_indication', i.prn_indication,
                'prn_interval_minutes', i.prn_interval_minutes,
                'prn_max_daily_dose', trim_scale(i.prn_max_daily_dose), 'prn_limit', i.prn_limit
            ) ORDER BY i.item_id)
            FROM public.prescription_item i WHERE i.prescription_id = p.prescription_id
        ), '[]'::jsonb))
    FROM public.prescription p WHERE p.prescription_id = p_id;
$$;

-- slot_start with no time zone is treated as Malaysia wall time, subject to preflight confirmation.
CREATE FUNCTION public.list_prescription_appointments()
RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
SET timezone = 'Asia/Kuala_Lumpur'
AS $$
    SELECT coalesce(jsonb_agg(jsonb_build_object(
        'appointment_id', a.appointment_id, 'patient_name', pt.full_name,
        'doctor_name', dr.full_name, 'consultation_date', s.slot_start::date,
        'has_prescription', EXISTS (SELECT FROM public.prescription p WHERE p.appointment_id = a.appointment_id)
    ) ORDER BY s.slot_start DESC, a.appointment_id DESC), '[]'::jsonb)
    FROM public.appointment a
    JOIN public.appointment_slot s USING (slot_id)
    JOIN public.doctor dr ON dr.doctor_id = s.doctor_id
    JOIN public.patient pt ON pt.patient_id = a.patient_id
    WHERE a.booking_status = 'COMPLETED' AND dr.doctor_id = rx_private.doctor_id()
      AND nullif(btrim(pt.full_name), '') IS NOT NULL
      AND nullif(btrim(dr.full_name), '') IS NOT NULL AND s.slot_start IS NOT NULL;
$$;

CREATE FUNCTION public.get_visit_prescription(p_appointment_id integer)
RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT rx_private.document(p.prescription_id)
    FROM public.prescription p
    JOIN public.appointment a ON a.appointment_id = p.appointment_id AND a.patient_id = p.patient_id
    JOIN public.appointment_slot s ON s.slot_id = a.slot_id AND s.doctor_id = p.doctor_id
    WHERE a.appointment_id = p_appointment_id AND a.booking_status = 'COMPLETED'
      AND p.doctor_id = rx_private.doctor_id();
$$;

CREATE FUNCTION public.issue_visit_prescription(p_appointment_id integer, p_items jsonb)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    v_patient integer;
    v_doctor integer;
    v_id integer;
    v_item jsonb;
BEGIN
    SELECT a.patient_id, dr.doctor_id INTO v_patient, v_doctor
    FROM public.appointment a
    JOIN public.appointment_slot s USING (slot_id)
    JOIN public.doctor dr ON dr.doctor_id = s.doctor_id
    JOIN public.user_account u ON u.user_id = dr.user_id
    WHERE a.appointment_id = p_appointment_id AND a.booking_status = 'COMPLETED'
      AND dr.doctor_id = rx_private.doctor_id()
      AND u.role = 'DOCTOR' AND u.account_status = 'ACTIVE' AND dr.is_active IS TRUE
    FOR UPDATE OF a FOR SHARE OF s, dr, u;
    IF NOT FOUND THEN RAISE EXCEPTION 'Appointment unavailable for prescription issuance' USING ERRCODE = '42501'; END IF;

    IF jsonb_typeof(p_items) IS DISTINCT FROM 'array' THEN
        RAISE EXCEPTION 'Medication items must be an array' USING ERRCODE = '22023';
    END IF;
    IF jsonb_array_length(p_items) NOT BETWEEN 1 AND 50 THEN
        RAISE EXCEPTION 'A prescription needs between 1 and 50 items' USING ERRCODE = '22023';
    END IF;
    IF EXISTS (SELECT FROM jsonb_array_elements(p_items) AS entries(item) WHERE NOT rx_private.valid_item(item)) THEN
        RAISE EXCEPTION 'Check medication fields, duration and PRN limits' USING ERRCODE = '22023';
    END IF;

    INSERT INTO public.prescription (appointment_id, patient_id, doctor_id, prescribed_at)
    VALUES (p_appointment_id, v_patient, v_doctor, statement_timestamp() AT TIME ZONE 'UTC')
    ON CONFLICT (appointment_id) DO NOTHING
    RETURNING prescription_id INTO v_id;
    IF NOT FOUND THEN RAISE EXCEPTION 'A prescription already exists for this appointment' USING ERRCODE = '23505'; END IF;

    FOR v_item IN SELECT value FROM jsonb_array_elements(p_items) LOOP
        INSERT INTO public.prescription_item (
            prescription_id, medicine_name, dosage, frequency, duration_days, instructions,
            dose_value, dose_unit, frequency_code, custom_frequency, duration_type,
            prn_indication, prn_interval_minutes, prn_max_daily_dose, prn_limit
        ) VALUES (
            v_id, btrim(v_item->>'medicine_name'),
            (v_item->>'dose_value') || ' ' || btrim(v_item->>'dose_unit'),
            coalesce(v_item->>'custom_frequency', v_item->>'frequency_code'),
            (v_item->>'duration_days')::integer, v_item->>'instructions',
            (v_item->>'dose_value')::numeric, btrim(v_item->>'dose_unit'),
            v_item->>'frequency_code', v_item->>'custom_frequency', v_item->>'duration_type',
            v_item->>'prn_indication', (v_item->>'prn_interval_minutes')::integer,
            (v_item->>'prn_max_daily_dose')::numeric, v_item->>'prn_limit'
        );
    END LOOP;
    RETURN rx_private.document(v_id);
END;
$$;

ALTER TABLE public.prescription ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.prescription_item ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON ALL FUNCTIONS IN SCHEMA rx_private FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.list_prescription_appointments(), public.get_visit_prescription(integer),
    public.issue_visit_prescription(integer,jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.list_prescription_appointments(), public.get_visit_prescription(integer),
    public.issue_visit_prescription(integer,jsonb) TO authenticated;

DO $$
DECLARE
    t regclass;
    columns text;
    actor text;
    seq text;
BEGIN
    FOREACH t IN ARRAY ARRAY['public.prescription'::regclass, 'public.prescription_item'::regclass] LOOP
        SELECT string_agg(quote_ident(attname), ', ') INTO columns
        FROM pg_attribute WHERE attrelid = t AND attnum > 0 AND NOT attisdropped;
        EXECUTE format('REVOKE ALL ON TABLE %s FROM PUBLIC, anon, authenticated', t);
        EXECUTE format('REVOKE ALL (%s) ON TABLE %s FROM PUBLIC, anon, authenticated', columns, t);
        seq := pg_get_serial_sequence(t::text,
            CASE WHEN t = 'public.prescription'::regclass THEN 'prescription_id' ELSE 'item_id' END);
        FOREACH actor IN ARRAY ARRAY['anon', 'authenticated'] LOOP
            IF has_table_privilege(actor, t, 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')
               OR has_any_column_privilege(actor, t, 'SELECT,INSERT,UPDATE,REFERENCES')
               OR has_sequence_privilege(actor, seq, 'USAGE,SELECT,UPDATE')
               OR has_schema_privilege(actor, 'rx_private', 'USAGE,CREATE')
               OR has_function_privilege(actor, 'rx_private.doctor_id()', 'EXECUTE')
               OR has_function_privilege(actor, 'rx_private.document(integer)', 'EXECUTE')
               OR has_function_privilege(actor, 'rx_private.valid_item(jsonb)', 'EXECUTE') THEN
                RAISE EXCEPTION 'Unexpected effective privilege on % for %', t, actor;
            END IF;
            IF current_setting('server_version_num')::integer >= 170000 THEN
                IF has_table_privilege(actor, t, 'MAINTAIN') THEN
                    RAISE EXCEPTION 'Unexpected MAINTAIN privilege on % for %', t, actor;
                END IF;
            END IF;
        END LOOP;
    END LOOP;
    IF EXISTS (
        SELECT FROM unnest(ARRAY['public.list_prescription_appointments()',
            'public.get_visit_prescription(integer)', 'public.issue_visit_prescription(integer,jsonb)']) AS f(signature)
        WHERE has_function_privilege('anon', signature, 'EXECUTE')
           OR NOT has_function_privilege('authenticated', signature, 'EXECUTE')
    ) THEN RAISE EXCEPTION 'Unexpected prescription RPC execution privileges'; END IF;
END;
$$;

COMMIT;
