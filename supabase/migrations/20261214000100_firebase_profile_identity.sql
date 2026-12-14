-- Firebase is PeopleHub's identity provider. Profiles must not require a matching
-- Supabase Auth user row. Child social tables continue to reference profiles.id.
alter table public.profiles
  drop constraint if exists profiles_id_fkey;

create unique index if not exists profiles_firebase_uid_unique
  on public.profiles (firebase_uid)
  where firebase_uid is not null;
