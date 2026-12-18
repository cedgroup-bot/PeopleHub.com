-- Distinguish owner-initiated Story archiving from deletion.
-- Archived Stories remain stored for the owner but are excluded from active feeds.
ALTER TABLE public.stories
  ADD COLUMN IF NOT EXISTS archived_at timestamptz;

CREATE INDEX IF NOT EXISTS stories_active_unarchived_author_created_idx
  ON public.stories(author_id, created_at DESC)
  WHERE deleted_at IS NULL AND archived_at IS NULL;
