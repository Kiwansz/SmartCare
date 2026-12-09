-- Restore the exact embedded original body in place, preserving the current
-- grants and signature. Keep MC issuance disabled until the guard is restored.
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $recovery$
DECLARE
    v_oid oid := to_regprocedure('public.complete_visit(integer)');
    v_source text;
    v_definition text;
    v_legacy text;
    v_hash text;
    v_begin integer;
    v_end integer;
    v_owner oid;
    v_acl aclitem[];
    v_marker constant text := '-- smartcare-complete-legacy ';
BEGIN
    SELECT prosrc, proowner, proacl, pg_catalog.pg_get_functiondef(oid)
      INTO v_source, v_owner, v_acl, v_definition
    FROM pg_catalog.pg_proc WHERE oid = v_oid;

    v_begin := strpos(v_source, v_marker);
    v_end := strpos(v_source, E'\n-- smartcare-complete-legacy-end\n');
    IF v_source IS NULL OR strpos(v_source, '-- smartcare-complete-guard-v1') = 0
       OR v_begin = 0 OR v_end <= v_begin + length(v_marker) + 32
       OR (length(v_definition) - length(replace(v_definition, v_source, ''))) <> length(v_source) THEN
        RAISE EXCEPTION 'Expected the Phase 1 guard and embedded legacy body';
    END IF;

    v_begin := v_begin + length(v_marker);
    v_hash := substring(v_source FROM v_begin FOR 32);
    v_begin := v_begin + 33;
    v_legacy := substring(v_source FROM v_begin FOR v_end - v_begin);
    IF md5(v_legacy) IS DISTINCT FROM v_hash THEN
        RAISE EXCEPTION 'Embedded legacy body changed; review before recovery';
    END IF;

    EXECUTE replace(v_definition, v_source, v_legacy);
    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_proc p
        WHERE p.oid = v_oid AND p.proowner = v_owner
          AND p.proacl IS NOT DISTINCT FROM v_acl AND p.prosrc = v_legacy
    ) THEN
        RAISE EXCEPTION 'Recovery changed function identity, permissions or body unexpectedly';
    END IF;
END;
$recovery$;

COMMIT;
