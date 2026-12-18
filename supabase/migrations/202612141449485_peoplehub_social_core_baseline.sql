-- Canonical PeopleHub social data baseline.
-- These tables are consumed by firebase-profile and are prerequisites for the
-- Pages/Groups, least-privilege, media, and Story migrations that follow.
-- IF NOT EXISTS keeps established installations and their existing data intact;
-- this migration supplies the missing schema on clean installations.

create table if not exists public.friendships (
  id uuid primary key default gen_random_uuid(),
  requester_id uuid not null references public.profiles(id) on delete cascade,
  addressee_id uuid not null references public.profiles(id) on delete cascade,
  status text not null default 'pending'
    check (status in ('pending', 'accepted', 'rejected', 'cancelled')),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check (requester_id <> addressee_id)
);

-- Treat A→B and B→A as the same relationship, preventing duplicate requests
-- and ambiguous maybeSingle() lookups under concurrent requests.
create unique index if not exists friendships_unordered_pair_uidx
  on public.friendships (
    least(requester_id, addressee_id),
    greatest(requester_id, addressee_id)
  );
create index if not exists friendships_requester_status_idx
  on public.friendships(requester_id, status, updated_at desc);
create index if not exists friendships_addressee_status_idx
  on public.friendships(addressee_id, status, updated_at desc);

create table if not exists public.posts (
  id uuid primary key default gen_random_uuid(),
  author_id uuid not null references public.profiles(id) on delete cascade,
  body text not null default '' check (char_length(body) <= 5000),
  visibility text not null default 'friends'
    check (visibility in ('public', 'friends')),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  deleted_at timestamptz
);

create index if not exists posts_author_created_idx
  on public.posts(author_id, created_at desc)
  where deleted_at is null;
create index if not exists posts_public_created_idx
  on public.posts(created_at desc)
  where deleted_at is null and visibility = 'public';

create table if not exists public.post_comments (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.posts(id) on delete cascade,
  author_id uuid not null references public.profiles(id) on delete cascade,
  body text not null check (char_length(trim(body)) between 1 and 2000),
  created_at timestamptz not null default now(),
  deleted_at timestamptz
);
create index if not exists post_comments_post_created_idx
  on public.post_comments(post_id, created_at asc)
  where deleted_at is null;

create table if not exists public.post_media (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.posts(id) on delete cascade,
  uploader_id uuid not null references public.profiles(id) on delete cascade,
  storage_path text not null unique,
  media_type text not null default 'image'
    check (media_type in ('image', 'video')),
  position integer not null default 0 check (position >= 0),
  created_at timestamptz not null default now()
);
create index if not exists post_media_post_position_idx
  on public.post_media(post_id, position, created_at);

create table if not exists public.post_reactions (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.posts(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  reaction text not null
    check (reaction in ('like', 'love', 'care', 'haha', 'wow', 'sad', 'angry')),
  created_at timestamptz not null default now(),
  unique (post_id, user_id)
);
create index if not exists post_reactions_post_idx
  on public.post_reactions(post_id);

create table if not exists public.post_shares (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.posts(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  caption text not null default '' check (char_length(caption) <= 500),
  created_at timestamptz not null default now(),
  unique (post_id, user_id)
);
create index if not exists post_shares_user_created_idx
  on public.post_shares(user_id, created_at desc);

-- The gateway's notification reader is user-scoped. Keep the recipient FK and
-- index explicit so two accounts cannot read each other's notifications.
create table if not exists public.notifications (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references public.profiles(id) on delete cascade,
  actor_id uuid references public.profiles(id) on delete set null,
  notification_type text not null,
  entity_type text not null,
  entity_id uuid,
  title text not null default '',
  body text not null default '',
  metadata jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now(),
  read_at timestamptz
);
create index if not exists notifications_user_created_idx
  on public.notifications(user_id, created_at desc);
create index if not exists notifications_user_unread_idx
  on public.notifications(user_id, created_at desc)
  where read_at is null;

alter table public.friendships enable row level security;
alter table public.posts enable row level security;
alter table public.post_comments enable row level security;
alter table public.post_media enable row level security;
alter table public.post_reactions enable row level security;
alter table public.post_shares enable row level security;
alter table public.notifications enable row level security;

-- All social reads/writes are performed by the Firebase-verifying Edge
-- Function with the service-role client. No direct client table access.
revoke all on table
  public.friendships,
  public.posts,
  public.post_comments,
  public.post_media,
  public.post_reactions,
  public.post_shares,
  public.notifications
from anon, authenticated;

grant all on table
  public.friendships,
  public.posts,
  public.post_comments,
  public.post_media,
  public.post_reactions,
  public.post_shares,
  public.notifications
to service_role;
