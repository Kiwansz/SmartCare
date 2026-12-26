-- ============================================================================
-- SmartCare: UNDO doctor_photo.sql.
-- Patients then see the doctor's initials again, and a doctor's Profile shows
-- an error if they try to change their photo.
--
-- The uploaded photos are NOT deleted by this script (Supabase does not allow
-- deleting storage files with SQL). To remove them as well: Storage >
-- doctor-photos > select all > Delete, then Storage > doctor-photos > Delete
-- bucket.
-- ============================================================================

drop policy if exists "doctor photo: signed-in users can view" on storage.objects;
drop policy if exists "doctor photo: own upload" on storage.objects;
drop policy if exists "doctor photo: own replace" on storage.objects;
drop policy if exists "doctor photo: own remove" on storage.objects;

drop function if exists public.set_my_doctor_photo(boolean);
drop function if exists public.sc_my_doctor_id();

alter table public.doctor drop column if exists photo_updated_at;
