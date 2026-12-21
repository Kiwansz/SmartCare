-- ============================================================================
-- SmartCare: UNDO patient_photo.sql.
-- Staff then see only the drawn pictures, and Profile shows an error if a
-- patient tries to change their photo.
--
-- The uploaded photos are NOT deleted by this script (Supabase does not allow
-- deleting storage files with SQL). To remove them as well: Storage >
-- patient-photos > select all > Delete, then Storage > patient-photos > Delete
-- bucket.
-- ============================================================================

drop policy if exists "patient photo: own or clinic can view" on storage.objects;
drop policy if exists "patient photo: own upload" on storage.objects;
drop policy if exists "patient photo: own replace" on storage.objects;
drop policy if exists "patient photo: own remove" on storage.objects;

drop function if exists public.set_my_photo(boolean);
drop function if exists public.sc_my_patient_id();

alter table public.patient drop column if exists photo_updated_at;
