-- PeopleHub video metadata is written only by the Firebase-verifying Edge Function.
-- Firebase UID is the durable owner identity; profile_id is optional enrichment.
create table if not exists public.videos (
  id uuid primary key default gen_random_uuid(),
  owner_firebase_uid text not null,
  profile_id uuid,
  title text not null check (char_length(title) between 1 and 200),
  description text not null default '' check (char_length(description) <= 5000),
  storage_path text not null unique,
  mime_type text not null check (mime_type in ('video/mp4', 'video/webm', 'video/quicktime')),
  size_bytes bigint not null check (size_bytes > 0 and size_bytes <= 52428800),
  duration_seconds integer check (duration_seconds is null or duration_seconds >= 0),
  visibility text not null default 'private' check (visibility in ('private', 'public')),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  constraint videos_owner_path_matches_uid check (storage_path like owner_firebase_uid || '/%')
);

-- Keep existing installations aligned with the canonical schema.
alter table public.videos
  add column if not exists updated_at timestamptz not null default now();

create index if not exists videos_owner_created_at_idx
  on public.videos (owner_firebase_uid, created_at desc);
create index if not exists videos_public_created_at_idx
  on public.videos (created_at desc)
  where visibility = 'public';

alter table public.videos enable row level security;
revoke all on table public.videos from anon, authenticated;
grant all on table public.videos to service_role;

-- Private bucket: playback is issued through short-lived signed URLs by the gateway.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'peoplehub-videos',
  'peoplehub-videos',
  false,
  52428800,
  array['video/mp4', 'video/webm', 'video/quicktime']
)
on conflict (id) do update
set public = false,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;
