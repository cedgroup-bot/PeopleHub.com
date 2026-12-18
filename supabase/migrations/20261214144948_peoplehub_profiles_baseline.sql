-- Canonical profile base table.
-- The following Firebase identity migration intentionally removes the auth.users
-- foreign key so Firebase-only accounts can own profiles without Supabase Auth rows.
-- IF NOT EXISTS preserves existing production installations and their existing data.
CREATE TABLE IF NOT EXISTS public.profiles (
  id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  username text,
  display_name text NOT NULL DEFAULT 'PeopleHub member'
    CHECK (char_length(display_name) BETWEEN 1 AND 80),
  bio text NOT NULL DEFAULT ''
    CHECK (char_length(bio) <= 160),
  avatar_url text,
  cover_url text,
  firebase_uid text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- Nullable usernames allow legacy accounts to be linked before choosing a handle.
CREATE UNIQUE INDEX IF NOT EXISTS profiles_username_uidx
  ON public.profiles (lower(username))
  WHERE username IS NOT NULL;

-- One Firebase identity may map to only one PeopleHub profile.
CREATE UNIQUE INDEX IF NOT EXISTS profiles_firebase_uid_uidx
  ON public.profiles (firebase_uid)
  WHERE firebase_uid IS NOT NULL;

ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;
