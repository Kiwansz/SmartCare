-- ============================================================================
-- SmartCare: patient profile photos.
-- Run once in the Supabase SQL Editor (all of it at once). Safe to run again.
-- Undo: patient_photo_rollback.sql
--
-- A patient may upload one photo of themself from Profile. Staff and doctors
-- then see it on the Patients screens; without a photo they see the drawn
-- picture as before.
--
-- Who can do what:
--   - The photo bucket is PRIVATE: no public links. Every read needs a login.
--   - A patient can upload, replace and remove only their own photo.
--   - STAFF, DOCTOR and ADMIN can view every patient's photo, and change none.
--   - Nobody else can view any photo (patients cannot see each other's).
--
-- Each patient has one file, "<patient_id>.jpg". patient.photo_updated_at says
-- the patient has a photo (null = none) and changes on every new upload, so
-- the app knows to load the new one.
-- ============================================================================

-- ---------------------------------------------------------------- 1. bucket
-- Private, JPEG only, at most 1 MB (the app sends about 100 KB).
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('patient-photos', 'patient-photos', false, 1048576, array['image/jpeg'])
on conflict (id) do update
  set public = false, file_size_limit = 1048576, allowed_mime_types = array['image/jpeg'];

-- ---------------------------------------------------------------- 2. column
alter table public.patient add column if not exists photo_updated_at timestamptz;

-- ---------------------------------------------------------------- 3. helper
-- The signed-in patient's patient_id (null for staff or nobody).
create or replace function public.sc_my_patient_id() returns integer
language sql stable security definer set search_path = public as $$
  select patient_id from patient where user_id = public.current_user_id() limit 1;
$$;

-- ---------------------------------------------------------------- 4. who may touch the files
drop policy if exists "patient photo: own or clinic can view" on storage.objects;
create policy "patient photo: own or clinic can view" on storage.objects
  for select to authenticated
  using (bucket_id = 'patient-photos'
         and (name = public.sc_my_patient_id() || '.jpg'
              or coalesce(public.current_role_name() in ('STAFF', 'DOCTOR', 'ADMIN'), false)));

drop policy if exists "patient photo: own upload" on storage.objects;
create policy "patient photo: own upload" on storage.objects
  for insert to authenticated
  with check (bucket_id = 'patient-photos' and name = public.sc_my_patient_id() || '.jpg');

drop policy if exists "patient photo: own replace" on storage.objects;
create policy "patient photo: own replace" on storage.objects
  for update to authenticated
  using (bucket_id = 'patient-photos' and name = public.sc_my_patient_id() || '.jpg')
  with check (bucket_id = 'patient-photos' and name = public.sc_my_patient_id() || '.jpg');

drop policy if exists "patient photo: own remove" on storage.objects;
create policy "patient photo: own remove" on storage.objects
  for delete to authenticated
  using (bucket_id = 'patient-photos' and name = public.sc_my_patient_id() || '.jpg');

-- ---------------------------------------------------------------- 5. the app calls this after an upload or removal
-- p_has_photo = true: the photo was uploaded (checked here). false: it was removed.
create or replace function public.set_my_photo(p_has_photo boolean) returns timestamptz
language plpgsql security definer set search_path = public as $$
declare
  v_patient integer := public.sc_my_patient_id();
  v_at      timestamptz;
begin
  if v_patient is null then
    raise exception '[SC] Only patients can change a profile photo.';
  end if;
  if p_has_photo and not exists (select 1 from storage.objects
                                  where bucket_id = 'patient-photos' and name = v_patient || '.jpg') then
    raise exception '[SC] The photo did not finish uploading. Please try again.';
  end if;

  v_at := case when p_has_photo then now() else null end;
  update patient set photo_updated_at = v_at where patient_id = v_patient;
  return v_at;
end;
$$;

revoke execute on function public.set_my_photo(boolean) from public, anon;
grant execute on function public.set_my_photo(boolean) to authenticated;
revoke execute on function public.sc_my_patient_id() from public, anon;
grant execute on function public.sc_my_patient_id() to authenticated;


-- ---------------------------------------------------------------- check (read-only)
-- Expect: the bucket (public = false), 4 policies, the column, set_my_photo.
select 'bucket' as item, id || ' public=' || public as detail from storage.buckets where id = 'patient-photos'
union all
select 'policy', policyname from pg_policies where schemaname = 'storage' and policyname like 'patient photo:%'
union all
select 'column', column_name from information_schema.columns
 where table_schema = 'public' and table_name = 'patient' and column_name = 'photo_updated_at'
union all
select 'function', proname from pg_proc where proname in ('set_my_photo', 'sc_my_patient_id');
