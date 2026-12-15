-- Private image storage for Feed, Profile, Page and Group posts.
-- Upload grants and read URLs are issued only by the Firebase-verifying Edge Function.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'peoplehub-post-media',
  'peoplehub-post-media',
  false,
  8388608,
  array['image/jpeg', 'image/png', 'image/webp']
)
on conflict (id) do update
set public = false,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

-- Keep post media metadata private to the authenticated gateway.
alter table public.post_media enable row level security;
revoke all on table public.post_media from anon, authenticated;
grant all on table public.post_media to service_role;
