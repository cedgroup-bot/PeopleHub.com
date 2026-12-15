-- PeopleHub Pages and Groups: ownership, membership, and repost destinations.
-- All client access remains routed through the Firebase-verified Edge Function.
create table if not exists public.pages (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid not null references public.profiles(id) on delete restrict,
  name text not null check (char_length(trim(name)) between 1 and 80),
  slug text not null unique check (slug ~ '^[a-z0-9][a-z0-9-]{1,59}$'),
  description text not null default '' check (char_length(description) <= 500),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists public.page_members (
  id uuid primary key default gen_random_uuid(),
  page_id uuid not null references public.pages(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  role text not null default 'member' check (role in ('owner','admin','editor','member')),
  created_at timestamptz not null default now(),
  unique (page_id, user_id)
);

create table if not exists public.groups (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid not null references public.profiles(id) on delete restrict,
  name text not null check (char_length(trim(name)) between 1 and 80),
  description text not null default '' check (char_length(description) <= 500),
  privacy text not null default 'public' check (privacy in ('public','private')),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists public.group_members (
  id uuid primary key default gen_random_uuid(),
  group_id uuid not null references public.groups(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  role text not null default 'member' check (role in ('owner','admin','moderator','member')),
  status text not null default 'active' check (status in ('active','pending','banned')),
  created_at timestamptz not null default now(),
  unique (group_id, user_id)
);

alter table public.posts
  add column if not exists page_id uuid references public.pages(id) on delete cascade,
  add column if not exists group_id uuid references public.groups(id) on delete cascade;

create index if not exists page_members_user_idx on public.page_members(user_id, page_id);
create index if not exists group_members_user_idx on public.group_members(user_id, group_id);
create index if not exists posts_page_created_idx on public.posts(page_id, created_at desc) where deleted_at is null;
create index if not exists posts_group_created_idx on public.posts(group_id, created_at desc) where deleted_at is null;

create table if not exists public.post_reposts (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.posts(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  destination_type text not null check (destination_type in ('profile','page','group')),
  page_id uuid references public.pages(id) on delete cascade,
  group_id uuid references public.groups(id) on delete cascade,
  caption text not null default '' check (char_length(caption) <= 500),
  created_at timestamptz not null default now(),
  check (
    (destination_type = 'profile' and page_id is null and group_id is null)
    or (destination_type = 'page' and page_id is not null and group_id is null)
    or (destination_type = 'group' and group_id is not null and page_id is null)
  )
);

create unique index if not exists post_reposts_profile_unique
  on public.post_reposts(post_id, user_id) where destination_type = 'profile';
create unique index if not exists post_reposts_page_unique
  on public.post_reposts(post_id, page_id) where destination_type = 'page';
create unique index if not exists post_reposts_group_unique
  on public.post_reposts(post_id, group_id) where destination_type = 'group';
create index if not exists post_reposts_user_created_idx on public.post_reposts(user_id, created_at desc);

alter table public.pages enable row level security;
alter table public.page_members enable row level security;
alter table public.groups enable row level security;
alter table public.group_members enable row level security;
alter table public.post_reposts enable row level security;
