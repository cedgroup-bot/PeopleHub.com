-- Firebase-authenticated PeopleHub video metadata and private media storage.
-- All metadata and storage operations are routed through firebase-profile Edge Function.
create table if not exists public.videos (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid not null references public.profiles(id) on delete cascade,
  title text not null check (char_length(trim(title)) between 1 and 120),
  description text not null default '' check (char_length(description) <= 2000),
  storage_path text not null unique,
  mime_type text not null check (mime_type in ('video/mp4', 'video/webm')),
  size_bytes bigint not null check (size_bytes > 0 and size_bytes <= 262144000),
  visibility text not null default 'public' check (visibility in ('public', 'private')),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create index if not exists videos_public_created_at_idx
  on public.videos (created_at desc) where visibility = 'public';
create index if not exists videos_owner_created_at_idx
  on public.videos (owner_id, created_at desc);

alter table public.videos enable row level security;
revoke all on public.videos from anon, authenticated;
grant all on public.videos to service_role;

-- The bucket is private. Signed upload/download URLs are minted only by the
-- Firebase-token-verifying Edge Function; no client-facing storage policies.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'peoplehub-videos',
  'peoplehub-videos',
  false,
  262144000,
  array['video/mp4', 'video/webm']
)
on conflict (id) do update set
  public = false,
  file_size_limit = excluded.file_size_limit,
  allowed_mime_types = excluded.allowed_mime_types;
