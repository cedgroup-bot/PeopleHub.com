-- Public read, owner-authorized write profile media. Upload grants are issued only by the Firebase-verifying Edge Function.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'peoplehub-profile-media',
  'peoplehub-profile-media',
  true,
  8388608,
  array['image/jpeg', 'image/png', 'image/webp']
)
on conflict (id) do update
set public = true,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

-- No direct client write policies: uploads and replacement cleanup go through the verified gateway.
