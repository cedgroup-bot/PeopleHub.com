-- PeopleHub: remove anonymous access to social data and prevent client-side TRUNCATE.
-- Firebase-authenticated requests are handled by the verified Edge Function.
-- Keep authenticated row-level grants intact where existing RLS policies govern them.
REVOKE ALL PRIVILEGES ON TABLE
  public.friendships,
  public.post_comments,
  public.post_media,
  public.post_reactions,
  public.post_shares,
  public.posts,
  public.stories
FROM anon;

REVOKE TRUNCATE ON TABLE
  public.chat_conversations,
  public.chat_messages,
  public.chat_participants,
  public.friendships,
  public.group_members,
  public.groups,
  public.page_members,
  public.pages,
  public.post_comments,
  public.post_media,
  public.post_reactions,
  public.post_reposts,
  public.post_shares,
  public.posts,
  public.profiles,
  public.stories
FROM authenticated;

-- Explicitly ensure anon cannot truncate any social table even if grants
-- were reintroduced on one of these tables later.
REVOKE TRUNCATE ON TABLE
  public.friendships,
  public.post_comments,
  public.post_media,
  public.post_reactions,
  public.post_shares,
  public.posts,
  public.stories
FROM anon;
