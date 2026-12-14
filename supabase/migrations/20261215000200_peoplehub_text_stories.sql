-- Text Stories expire automatically after 24 hours and are only returned to the author,
-- accepted friends, or all users when marked public. Media uploads are not enabled here.
create table if not exists public.stories (
  id uuid primary key default gen_random_uuid(),
  author_id uuid not null references public.profiles(id) on delete cascade,
  body text not null check (char_length(trim(body)) between 1 and 1000),
  visibility text not null default 'friends' check (visibility in ('public','friends')),
  created_at timestamptz not null default now(),
  expires_at timestamptz not null default (now() + interval '24 hours'),
  deleted_at timestamptz,
  check (expires_at > created_at)
);
create index if not exists stories_active_author_created_idx
  on public.stories(author_id, created_at desc) where deleted_at is null;
create index if not exists stories_expiry_idx on public.stories(expires_at) where deleted_at is null;
alter table public.stories enable row level security;
