-- ============================================================================
-- SmartCare: doctor profile photos.
-- Run once in the Supabase SQL Editor (all of it at once). Safe to run again.
-- Undo: doctor_photo_rollback.sql
--
-- A doctor may upload one photo of themself from their Profile. Patients then
-- see it beside the doctor's name on their Home "Next appointment" card, so
-- they know who they will see; without a photo they see the initials as before.
--
-- Who can do what:
--   - The photo bucket is PRIVATE: no public links. Every read needs a login.
--   - Any signed-in user (patients and clinic) can view doctor photos, the
--     same as doctor names and specialisations today.
--   - A doctor can upload, replace and remove only their own photo.
--   - Receptionists and nurses have no photo (patients never see them in the app).
--
-- Each doctor has one file, "<doctor_id>.jpg". doctor.photo_updated_at says
-- the doctor has a photo (null = none) and changes on every new upload, so the
-- app knows to load the new one.
--
-- Separate from patient_photo.sql: either can be run without the other.
-- ============================================================================

-- ---------------------------------------------------------------- 1. bucket
-- Private, JPEG only, at most 1 MB (the app sends about 100 KB).
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('doctor-photos', 'doctor-photos', false, 1048576, array['image/jpeg'])
on conflict (id) do update
  set public = false, file_size_limit = 1048576, allowed_mime_types = array['image/jpeg'];

-- ---------------------------------------------------------------- 2. column
alter table public.doctor add column if not exists photo_updated_at timestamptz;

-- ---------------------------------------------------------------- 3. helper
-- The signed-in doctor's doctor_id (null for anyone else).
create or replace function public.sc_my_doctor_id() returns integer
language sql stable security definer set search_path = public as $$
  select doctor_id from doctor where user_id = public.current_user_id() limit 1;
$$;

-- ---------------------------------------------------------------- 4. who may touch the files
drop policy if exists "doctor photo: signed-in users can view" on storage.objects;
create policy "doctor photo: signed-in users can view" on storage.objects
  for select to authenticated
  using (bucket_id = 'doctor-photos');

drop policy if exists "doctor photo: own upload" on storage.objects;
create policy "doctor photo: own upload" on storage.objects
  for insert to authenticated
  with check (bucket_id = 'doctor-photos' and name = public.sc_my_doctor_id() || '.jpg');

drop policy if exists "doctor photo: own replace" on storage.objects;
create policy "doctor photo: own replace" on storage.objects
  for update to authenticated
  using (bucket_id = 'doctor-photos' and name = public.sc_my_doctor_id() || '.jpg')
  with check (bucket_id = 'doctor-photos' and name = public.sc_my_doctor_id() || '.jpg');

drop policy if exists "doctor photo: own remove" on storage.objects;
create policy "doctor photo: own remove" on storage.objects
  for delete to authenticated
  using (bucket_id = 'doctor-photos' and name = public.sc_my_doctor_id() || '.jpg');

-- ---------------------------------------------------------------- 5. the app calls this after an upload or removal
-- p_has_photo = true: the photo was uploaded (checked here). false: it was removed.
create or replace function public.set_my_doctor_photo(p_has_photo boolean) returns timestamptz
language plpgsql security definer set search_path = public as $$
declare
  v_doctor integer := public.sc_my_doctor_id();
  v_at     timestamptz;
begin
  if v_doctor is null then
    raise exception '[SC] Only doctors can change a doctor photo.';
  end if;
  if p_has_photo and not exists (select 1 from storage.objects
                                  where bucket_id = 'doctor-photos' and name = v_doctor || '.jpg') then
    raise exception '[SC] The photo did not finish uploading. Please try again.';
  end if;

  v_at := case when p_has_photo then now() else null end;
  update doctor set photo_updated_at = v_at where doctor_id = v_doctor;
  return v_at;
end;
$$;

revoke execute on function public.set_my_doctor_photo(boolean) from public, anon;
grant execute on function public.set_my_doctor_photo(boolean) to authenticated;
revoke execute on function public.sc_my_doctor_id() from public, anon;
grant execute on function public.sc_my_doctor_id() to authenticated;


-- ---------------------------------------------------------------- check (read-only)
-- Expect: the bucket (public = false), 4 policies, the column, 2 functions.
select 'bucket' as item, id || ' public=' || public as detail from storage.buckets where id = 'doctor-photos'
union all
select 'policy', policyname from pg_policies where schemaname = 'storage' and policyname like 'doctor photo:%'
union all
select 'column', column_name from information_schema.columns
 where table_schema = 'public' and table_name = 'doctor' and column_name = 'photo_updated_at'
union all
select 'function', proname from pg_proc where proname in ('set_my_doctor_photo', 'sc_my_doctor_id');
