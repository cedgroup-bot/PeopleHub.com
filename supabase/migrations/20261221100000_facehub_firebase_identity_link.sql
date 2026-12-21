-- Link verified Firebase identities to FaceHUB profile UUIDs.
-- Existing profiles remain untouched until the gateway safely links a confirmed
-- Firebase email to a legacy Supabase Auth account or creates a new profile.
alter table public.profiles
  add column if not exists firebase_uid text;

create unique index if not exists profiles_firebase_uid_uidx
  on public.profiles (firebase_uid)
  where firebase_uid is not null;
