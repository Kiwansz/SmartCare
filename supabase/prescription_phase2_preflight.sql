-- Read-only catalog checks. Does not inspect prescription or patient rows.
BEGIN READ ONLY;
SELECT current_user, current_setting('server_version'), current_setting('TimeZone');
SELECT c.relname, c.relkind, c.relowner::regrole AS owner, c.relrowsecurity, c.relforcerowsecurity, c.relacl
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND c.relname IN
    ('prescription','prescription_item','appointment','appointment_slot','doctor','patient','user_account');
SELECT c.table_name, c.column_name, c.data_type, c.is_nullable, c.column_default,
       c.character_maximum_length, c.numeric_precision, c.numeric_scale
FROM information_schema.columns c
WHERE c.table_schema = 'public' AND c.table_name IN
    ('prescription','prescription_item','appointment','appointment_slot','doctor','patient','user_account')
ORDER BY c.table_name, c.ordinal_position;
SELECT c.conrelid::regclass AS relation, c.conname, pg_get_constraintdef(c.oid)
FROM pg_constraint c WHERE c.conrelid IN
    ('public.prescription'::regclass,'public.prescription_item'::regclass,'public.appointment'::regclass,
     'public.appointment_slot'::regclass,'public.doctor'::regclass,'public.patient'::regclass,'public.user_account'::regclass);
SELECT * FROM pg_policies WHERE schemaname = 'public' AND tablename IN
    ('prescription','prescription_item','appointment','appointment_slot','doctor','patient','user_account');
SELECT attrelid::regclass AS relation, attname, attacl FROM pg_attribute
WHERE attrelid IN ('public.prescription'::regclass,'public.prescription_item'::regclass)
  AND attnum > 0 AND NOT attisdropped AND attacl IS NOT NULL;
SELECT pg_get_serial_sequence('public.prescription','prescription_id') AS prescription_sequence,
       pg_get_serial_sequence('public.prescription_item','item_id') AS item_sequence;
SELECT DISTINCT r.ev_class::regclass AS dependent_view, d.refobjid::regclass AS prescription_relation
FROM pg_depend d JOIN pg_rewrite r ON r.oid = d.objid AND d.classid = 'pg_rewrite'::regclass
WHERE d.refclassid = 'pg_class'::regclass
  AND d.refobjid IN ('public.prescription'::regclass, 'public.prescription_item'::regclass);
SELECT tgrelid::regclass, tgname FROM pg_trigger WHERE NOT tgisinternal
  AND tgrelid IN ('public.prescription'::regclass,'public.prescription_item'::regclass);
-- Review callable privileged functions that mention prescriptions, and any dynamic SQL paths.
SELECT p.oid::regprocedure AS function, p.proowner::regrole AS owner, p.prosecdef, p.proconfig,
       has_function_privilege('anon',p.oid,'EXECUTE') AS anon_execute,
       has_function_privilege('authenticated',p.oid,'EXECUTE') AS authenticated_execute
FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
WHERE p.prokind = 'f' AND n.nspname IN ('public','mc_private','rx_private')
  AND (p.proname IN ('actor_account_id','current_user_id','current_role_name','complete_visit')
       OR p.prosrc ~* 'prescription|execute[[:space:]]');
-- Sensitive identity and assignment UPDATE permissions must be false for both client roles.
SELECT r.role_name, v.relation, v.column_name,
       has_column_privilege(r.role_name, v.relation, v.column_name, 'UPDATE') AS can_update
FROM (VALUES ('anon'), ('authenticated')) r(role_name)
CROSS JOIN (VALUES ('public.appointment','slot_id'), ('public.appointment','patient_id'),
    ('public.appointment','booking_status'), ('public.appointment_slot','doctor_id'),
    ('public.doctor','user_id'), ('public.doctor','is_active'),
    ('public.user_account','email'), ('public.user_account','role'), ('public.user_account','account_status')
) v(relation,column_name);
ROLLBACK;
