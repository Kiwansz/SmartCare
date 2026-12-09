-- Rollback-only dry run. Run the entire script as the SQL migration owner in staging.
-- Replaces only the function body in place. The deployed legacy body remains
-- responsible for all existing clinic-role, booking and attendance rules.
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $migration$
DECLARE
    v_oid oid := to_regprocedure('public.complete_visit(integer)');
    v_old text;
    v_definition text;
    v_new text;
    v_owner oid;
    v_acl aclitem[];
    v_attendance regclass := to_regclass('public.clinic_attendance');
    v_guard constant text := $guard$
BEGIN
    -- smartcare-complete-guard-v1
    DECLARE
        guard_role text := public.current_role_name();
        guard_state text;
        guard_slot_id integer;
    BEGIN
        IF guard_role IN ('DOCTOR', 'STAFF') THEN
            -- Serialize completions for this visit and hold the lock until
            -- the existing function has finished its validation and writes.
            SELECT a.booking_status::text, a.slot_id
              INTO guard_state, guard_slot_id
            FROM public.appointment a
            WHERE a.appointment_id = $1
            FOR UPDATE;

            IF guard_role = 'DOCTOR' THEN
                PERFORM 1
                FROM public.appointment_slot s
                JOIN public.doctor d ON d.doctor_id = s.doctor_id
                JOIN public.user_account u ON u.user_id = d.user_id
                JOIN auth.users au ON au.id = auth.uid() AND lower(au.email) = lower(u.email)
                WHERE s.slot_id = guard_slot_id
                  AND u.user_id = public.current_user_id()
                  AND lower(au.email) = lower(auth.jwt()->>'email')
                  AND (SELECT count(*) FROM public.user_account other_account
                       WHERE lower(other_account.email) = lower(au.email)) = 1
                  AND (SELECT count(*) FROM auth.users other_auth
                       WHERE lower(other_auth.email) = lower(au.email)) = 1
                  AND u.role = 'DOCTOR' AND u.account_status = 'ACTIVE'
                  AND d.is_active IS TRUE
                FOR SHARE OF s, d, u;

                IF NOT FOUND THEN
                    RAISE EXCEPTION '[SC] This appointment is not assigned to an active doctor account for this user.'
                        USING ERRCODE = '42501';
                END IF;
            END IF;

            IF guard_state = 'COMPLETED' THEN
                RAISE EXCEPTION '[SC] This visit is already completed.' USING ERRCODE = '55000';
            END IF;

            -- Count rows, including rows with a null or duplicated ID.
            -- Zero or one row goes to the original attendance validation.
            IF guard_state IS NOT NULL AND (
                SELECT count(*) FROM (
                    SELECT 1 FROM public.clinic_attendance r
                    WHERE r.appointment_id = $1
                    LIMIT 2
                ) matching_attendance
            ) > 1 THEN
                RAISE EXCEPTION '[SC] This visit has conflicting attendance records.'
                    USING ERRCODE = '21000';
            END IF;
        END IF;
    END;
    -- Preserve the usual initial FOUND and row count for the legacy body.
    PERFORM 1 WHERE false;
$guard$;
BEGIN
    IF v_oid IS NULL THEN
        RAISE EXCEPTION 'Expected public.complete_visit(integer)';
    END IF;

    SELECT p.prosrc, p.proowner, p.proacl, pg_catalog.pg_get_functiondef(p.oid)
      INTO v_old, v_owner, v_acl, v_definition
    FROM pg_catalog.pg_proc p
    JOIN pg_catalog.pg_language l ON l.oid = p.prolang
    WHERE p.oid = v_oid AND l.lanname = 'plpgsql'
      AND p.prosecdef AND p.prokind = 'f'
      AND p.proargnames[1] = 'p_appointment_id';

    -- Require a plain PL/pgSQL body. Do not rewrite unreviewed source shapes,
    -- compiler directives, or a function already patched by this migration.
    IF v_old IS NULL OR v_old !~* '^[[:space:]]*(DECLARE|BEGIN)[[:space:]]'
       OR v_old !~* 'END[[:space:]]*;?[[:space:]]*$'
       OR strpos(v_old, 'smartcare-complete-') <> 0
       OR (length(v_definition) - length(replace(v_definition, v_old, ''))) <> length(v_old) THEN
        RAISE EXCEPTION 'Unexpected complete_visit definition; review the live body before adapting this migration';
    END IF;

    -- Verify the known relation rather than guessing from legacy source text.
    -- It may be a table or view. No keys or sequence are required.
    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_class c
        WHERE c.oid = v_attendance AND c.relkind IN ('r', 'p', 'v')
    ) OR EXISTS (
        SELECT 1 FROM (VALUES
            ('attendance_id', 'integer'::regtype),
            ('appointment_id', 'integer'::regtype),
            ('attendance_status', 'varchar'::regtype),
            ('checkin_time', 'timestamp without time zone'::regtype)
        ) AS expected(column_name, column_type)
        WHERE NOT EXISTS (
            SELECT 1 FROM pg_catalog.pg_attribute a
            WHERE a.attrelid = v_attendance AND a.attname = expected.column_name
              AND a.atttypid = expected.column_type
              AND a.attnum > 0 AND NOT a.attisdropped
        )
    ) THEN
        RAISE EXCEPTION 'Expected the verified public.clinic_attendance relation and column types';
    END IF;
    IF NOT has_column_privilege(v_owner, v_attendance, 'appointment_id', 'SELECT') THEN
        RAISE EXCEPTION 'complete_visit owner cannot read clinic_attendance.appointment_id';
    END IF;

    v_new := v_guard || '-- smartcare-complete-legacy ' || md5(v_old) || E'\n'
             || v_old || E'\n-- smartcare-complete-legacy-end\n'
             || CASE WHEN v_old ~ ';[[:space:]]*$' THEN '' ELSE E';\n' END
             || E'END;\n';

    EXECUTE replace(v_definition, v_old, v_new);

    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_proc p
        WHERE p.oid = v_oid AND p.proowner = v_owner
          AND p.proacl IS NOT DISTINCT FROM v_acl AND p.prosrc = v_new
    ) THEN
        RAISE EXCEPTION 'Function identity, permissions or body changed unexpectedly';
    END IF;
END;
$migration$;


-- Fictional staging fixtures only. Adjust appointment ID 5 if it is no longer
-- BOOKED or CONFIRMED, has attendance, or has no active assigned doctor.
-- The guard and every fixture change roll back together.
-- Insert one base-table fixture. The unique appointment key prevents a second.
DO $test$
DECLARE
    v_appointment integer := 5;
    v_staff_user integer := 13;
    v_unassigned_user integer := 20;
    v_assigned_user integer;
    v_state text;
    v_actors jsonb;
    v_match_count integer;
BEGIN
    SELECT a.booking_status::text, d.user_id
      INTO v_state, v_assigned_user
    FROM public.appointment a
    JOIN public.appointment_slot s ON s.slot_id = a.slot_id
    JOIN public.doctor d ON d.doctor_id = s.doctor_id
    JOIN public.user_account u ON u.user_id = d.user_id
    WHERE a.appointment_id = v_appointment AND d.is_active IS TRUE
      AND u.role = 'DOCTOR' AND u.account_status = 'ACTIVE'
    FOR UPDATE OF a;

    IF v_state IS NULL OR v_state NOT IN ('BOOKED', 'CONFIRMED') THEN
        RAISE EXCEPTION 'Use a fictional active booking with an active assigned doctor';
    END IF;
    IF v_assigned_user = v_unassigned_user THEN
        v_unassigned_user := 14;
    END IF;

    WITH expected(actor, user_id, app_role) AS (
        VALUES ('assigned', v_assigned_user, 'DOCTOR'),
               ('unassigned', v_unassigned_user, 'DOCTOR'),
               ('staff', v_staff_user, 'STAFF')
    ), mapped AS (
        SELECT e.actor, au.id, au.email
        FROM expected e
        JOIN public.user_account u ON u.user_id = e.user_id
        JOIN auth.users au ON lower(au.email) = lower(u.email)
        WHERE u.role::text = e.app_role AND u.account_status = 'ACTIVE'
          AND (SELECT count(*) FROM public.user_account other_account
               WHERE lower(other_account.email) = lower(u.email)) = 1
          AND (
              e.actor <> 'unassigned' OR EXISTS (
                  SELECT 1 FROM public.doctor d
                  WHERE d.user_id = u.user_id AND d.is_active IS TRUE
              )
          )
    )
    SELECT jsonb_object_agg(actor, jsonb_build_array(id, email)), count(*)
      INTO v_actors, v_match_count
    FROM mapped;

    IF v_match_count <> 3 OR NOT (v_actors ?& ARRAY['assigned', 'unassigned', 'staff']) THEN
        RAISE EXCEPTION 'Expected one active Auth mapping per fictional actor';
    END IF;

    IF EXISTS (
        SELECT 1 FROM public.attendance_record WHERE appointment_id = v_appointment
    ) THEN
        RAISE EXCEPTION 'Use a fictional booking without an existing attendance row';
    END IF;

    PERFORM set_config('smartcare_complete_test.fixtures', jsonb_build_object(
        'appointment_id', v_appointment,
        'booking_status', v_state, 'staff_user_id', v_staff_user, 'actors', v_actors
    )::text, true);
END;
$test$;

-- Without a check-in, the assigned doctor must still be denied by the
-- original attendance validation. Both returned errors and raised business
-- errors are allowed here; the booking state must remain unchanged.
SET LOCAL ROLE authenticated;
DO $test$
DECLARE
    cfg jsonb := current_setting('smartcare_complete_test.fixtures')::jsonb;
    v_actor jsonb := cfg->'actors'->'assigned';
BEGIN
    PERFORM set_config('request.jwt.claim.sub', v_actor->>0, true);
    PERFORM set_config('request.jwt.claims', jsonb_build_object(
        'sub', v_actor->>0, 'email', v_actor->>1, 'role', 'authenticated'
    )::text, true);
    BEGIN
        PERFORM public.complete_visit((cfg->>'appointment_id')::integer);
    EXCEPTION WHEN raise_exception OR insufficient_privilege OR object_not_in_prerequisite_state THEN
        NULL;
    END;
END;
$test$;
RESET ROLE;

DO $test$
DECLARE
    cfg jsonb := current_setting('smartcare_complete_test.fixtures')::jsonb;
    v_appointment integer := (cfg->>'appointment_id')::integer;
    v_staff_id integer;
    v_next_id bigint;
    v_state text;
BEGIN
    SELECT booking_status::text INTO v_state
    FROM public.appointment WHERE appointment_id = v_appointment;
    IF v_state IS DISTINCT FROM cfg->>'booking_status' THEN
        RAISE EXCEPTION 'A visit without attendance was completed';
    END IF;

    SELECT staff_id INTO STRICT v_staff_id
    FROM public.staff WHERE user_id = (cfg->>'staff_user_id')::integer;

    LOCK TABLE public.attendance_record IN SHARE ROW EXCLUSIVE MODE;
    IF EXISTS (SELECT 1 FROM public.attendance_record WHERE appointment_id = v_appointment) THEN
        RAISE EXCEPTION 'Expected no attendance before inserting the fictional fixture';
    END IF;

    -- Supply a temporary primary key explicitly without advancing a sequence.
    SELECT greatest(coalesce(max(attendance_id)::bigint, 0), 0) + 1
      INTO v_next_id FROM public.attendance_record;
    IF v_next_id > 2147483647 THEN
        RAISE EXCEPTION 'No room for a fictional integer attendance ID';
    END IF;
    INSERT INTO public.attendance_record (
        attendance_id, appointment_id, attendance_status, checked_in_at, handled_by_staff_id
    ) VALUES (
        v_next_id::integer, v_appointment, 'CHECKED_IN',
        statement_timestamp() AT TIME ZONE 'Asia/Kuala_Lumpur', v_staff_id
    );

    IF (SELECT count(*) FROM public.clinic_attendance
        WHERE appointment_id = v_appointment AND attendance_status = 'CHECKED_IN') <> 1 THEN
        RAISE EXCEPTION 'Expected the checked-in fixture to be visible through clinic_attendance';
    END IF;
END;
$test$;

SET LOCAL ROLE authenticated;
DO $test$
DECLARE
    cfg jsonb := current_setting('smartcare_complete_test.fixtures')::jsonb;
    v_actor jsonb := cfg->'actors'->'unassigned';
BEGIN
    PERFORM set_config('request.jwt.claim.sub', v_actor->>0, true);
    PERFORM set_config('request.jwt.claims', jsonb_build_object(
        'sub', v_actor->>0, 'email', v_actor->>1, 'role', 'authenticated'
    )::text, true);
    BEGIN
        PERFORM public.complete_visit((cfg->>'appointment_id')::integer);
        RAISE EXCEPTION 'An unassigned doctor was not denied';
    EXCEPTION WHEN insufficient_privilege THEN
        IF SQLERRM NOT LIKE '[SC] This appointment is not assigned%' THEN
            RAISE;
        END IF;
    END;
END;
$test$;
RESET ROLE;

DO $test$
DECLARE
    cfg jsonb := current_setting('smartcare_complete_test.fixtures')::jsonb;
    v_appointment integer := (cfg->>'appointment_id')::integer;
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.appointment
        WHERE appointment_id = v_appointment AND booking_status::text = cfg->>'booking_status'
    ) OR NOT EXISTS (
        SELECT 1 FROM public.attendance_record
        WHERE appointment_id = v_appointment AND attendance_status = 'CHECKED_IN'
    ) THEN
        RAISE EXCEPTION 'Expected the original booking status and the same checked-in fixture';
    END IF;
END;
$test$;

-- Reuse the same checked-in fixture for the doctor and staff positive paths.
SAVEPOINT before_doctor_completion;
SET LOCAL ROLE authenticated;
DO $test$
DECLARE
    cfg jsonb := current_setting('smartcare_complete_test.fixtures')::jsonb;
    v_actor jsonb := cfg->'actors'->'assigned';
BEGIN
    PERFORM set_config('request.jwt.claim.sub', v_actor->>0, true);
    PERFORM set_config('request.jwt.claims', jsonb_build_object(
        'sub', v_actor->>0, 'email', v_actor->>1, 'role', 'authenticated'
    )::text, true);
    PERFORM public.complete_visit((cfg->>'appointment_id')::integer);
END;
$test$;
RESET ROLE;
DO $test$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.appointment
        WHERE appointment_id = (current_setting('smartcare_complete_test.fixtures')::jsonb->>'appointment_id')::integer
          AND booking_status = 'COMPLETED'
    ) THEN
        RAISE EXCEPTION 'Assigned doctor did not complete the visit';
    END IF;
END;
$test$;
ROLLBACK TO SAVEPOINT before_doctor_completion;
RELEASE SAVEPOINT before_doctor_completion;

DO $test$
DECLARE
    cfg jsonb := current_setting('smartcare_complete_test.fixtures')::jsonb;
    v_appointment integer := (cfg->>'appointment_id')::integer;
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.appointment
        WHERE appointment_id = v_appointment AND booking_status::text = cfg->>'booking_status'
    ) OR NOT EXISTS (
        SELECT 1 FROM public.attendance_record
        WHERE appointment_id = v_appointment AND attendance_status = 'CHECKED_IN'
    ) THEN
        RAISE EXCEPTION 'Expected the original booking status and the same checked-in fixture';
    END IF;
END;
$test$;

SET LOCAL ROLE authenticated;
DO $test$
DECLARE
    cfg jsonb := current_setting('smartcare_complete_test.fixtures')::jsonb;
    v_actor jsonb := cfg->'actors'->'staff';
    v_appointment integer := (cfg->>'appointment_id')::integer;
BEGIN
    PERFORM set_config('request.jwt.claim.sub', v_actor->>0, true);
    PERFORM set_config('request.jwt.claims', jsonb_build_object(
        'sub', v_actor->>0, 'email', v_actor->>1, 'role', 'authenticated'
    )::text, true);
    PERFORM public.complete_visit(v_appointment);
    BEGIN
        PERFORM public.complete_visit(v_appointment);
        RAISE EXCEPTION 'A second visit completion was not rejected';
    EXCEPTION WHEN object_not_in_prerequisite_state THEN
        IF SQLERRM <> '[SC] This visit is already completed.' THEN
            RAISE;
        END IF;
    END;
END;
$test$;
RESET ROLE;

DO $test$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.appointment
        WHERE appointment_id = (current_setting('smartcare_complete_test.fixtures')::jsonb->>'appointment_id')::integer
          AND booking_status = 'COMPLETED'
    ) THEN
        RAISE EXCEPTION 'Staff could not complete the checked-in visit';
    END IF;
END;
$test$;

-- The appointment row lock serializes same-appointment completion calls.
-- A simultaneous-request test through the staging API is still recommended.

ROLLBACK;
