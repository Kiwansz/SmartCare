-- Permanent migration. Dry-run the same patch with fictional fixtures first.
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

COMMIT;
