-- Firebase is PeopleHub's identity provider. Profiles must not require a matching
-- Supabase Auth user row. Child social tables continue to reference profiles.id.
alter table public.profiles
  drop constraint if exists profiles_id_fkey;

-- A partial unique index on firebase_uid already exists in this project:
-- profiles_firebase_uid_uidx. Do not create a duplicate index here.
