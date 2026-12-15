-- Additive compatibility migration for existing media Stories and direct chats.
-- The original Stories table predates text Stories, so CREATE TABLE IF NOT EXISTS
-- alone cannot add the fields expected by the Firebase gateway.
ALTER TABLE public.stories
  ADD COLUMN IF NOT EXISTS body text,
  ADD COLUMN IF NOT EXISTS visibility text NOT NULL DEFAULT 'friends',
  ADD COLUMN IF NOT EXISTS deleted_at timestamptz;

-- Older installations have media columns; fresh installations created by the
-- text-story migration do not. Make those legacy columns optional only if present.
DO $$
BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema='public' AND table_name='stories' AND column_name='storage_path'
  ) THEN
    ALTER TABLE public.stories ALTER COLUMN storage_path DROP NOT NULL;
  END IF;
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema='public' AND table_name='stories' AND column_name='media_type'
  ) THEN
    ALTER TABLE public.stories ALTER COLUMN media_type DROP NOT NULL;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM pg_constraint
    WHERE conname='stories_body_optional_check'
      AND conrelid='public.stories'::regclass
  ) THEN
    ALTER TABLE public.stories
      ADD CONSTRAINT stories_body_optional_check
      CHECK (body IS NULL OR char_length(trim(body)) BETWEEN 1 AND 1000);
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM pg_constraint
    WHERE conname='stories_visibility_check'
      AND conrelid='public.stories'::regclass
  ) THEN
    ALTER TABLE public.stories
      ADD CONSTRAINT stories_visibility_check
      CHECK (visibility IN ('public', 'friends'));
  END IF;
END $$;

CREATE INDEX IF NOT EXISTS stories_active_author_created_idx
  ON public.stories(author_id, created_at DESC)
  WHERE deleted_at IS NULL;

-- Canonical participant pair prevents duplicate direct conversations under races.
ALTER TABLE public.chat_conversations
  ADD COLUMN IF NOT EXISTS participant_a uuid REFERENCES public.profiles(id) ON DELETE CASCADE,
  ADD COLUMN IF NOT EXISTS participant_b uuid REFERENCES public.profiles(id) ON DELETE CASCADE;

WITH participant_pairs AS (
  SELECT conversation_id,
         min(user_id::text)::uuid AS participant_a,
         max(user_id::text)::uuid AS participant_b
  FROM public.chat_participants
  GROUP BY conversation_id
  HAVING count(*) = 2
)
UPDATE public.chat_conversations AS conversations
SET participant_a = pairs.participant_a,
    participant_b = pairs.participant_b
FROM participant_pairs AS pairs
WHERE conversations.id = pairs.conversation_id
  AND conversations.participant_a IS NULL
  AND conversations.participant_b IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS chat_conversations_direct_pair_uidx
  ON public.chat_conversations(participant_a, participant_b)
  WHERE participant_a IS NOT NULL
    AND participant_b IS NOT NULL
    AND participant_a < participant_b;
