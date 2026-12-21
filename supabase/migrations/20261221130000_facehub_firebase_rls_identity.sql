-- Resolve the verified Firebase subject to the linked FaceHUB profile UUID.
-- Firebase's sub is a text UID, so auth.uid() is not valid for these UUID-owned rows.
-- This helper is SECURITY DEFINER only to read the trusted profile mapping; callers
-- cannot supply or override the UID, and the issuer is pinned to the Firebase project.

create or replace function private.current_facehub_profile_id()
returns uuid
language sql
stable
security definer
set search_path = ''
as $function$
  select p.id
  from public.profiles p
  where p.firebase_uid = (select auth.jwt() ->> 'sub')
    and (select auth.jwt() ->> 'iss') = 'https://securetoken.google.com/peoplehub-bdc03'
  limit 1;
$function$;

revoke all on function private.current_facehub_profile_id() from public, anon;
grant execute on function private.current_facehub_profile_id() to authenticated;

create or replace function private.is_conversation_member(target_conversation_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $function$
  select exists (
    select 1
    from public.conversation_members cm
    where cm.conversation_id = target_conversation_id
      and cm.user_id = (select private.current_facehub_profile_id())
  );
$function$;

create or replace function private.is_conversation_creator(target_conversation_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $function$
  select exists (
    select 1
    from public.conversations c
    where c.id = target_conversation_id
      and c.created_by = (select private.current_facehub_profile_id())
  );
$function$;

-- Conversations
drop policy if exists conversations_create_self on public.conversations;
create policy conversations_create_self on public.conversations
  for insert to authenticated
  with check (created_by = (select private.current_facehub_profile_id()));

drop policy if exists conversations_read_member on public.conversations;
create policy conversations_read_member on public.conversations
  for select to authenticated
  using ((select private.is_conversation_member(id)));

drop policy if exists conversations_update_creator on public.conversations;
create policy conversations_update_creator on public.conversations
  for update to authenticated
  using (created_by = (select private.current_facehub_profile_id()))
  with check (created_by = (select private.current_facehub_profile_id()));

-- Conversation membership
drop policy if exists conversation_members_read_same_conversation on public.conversation_members;
create policy conversation_members_read_same_conversation on public.conversation_members
  for select to authenticated
  using ((select private.is_conversation_member(conversation_id)));

drop policy if exists conversation_members_insert_creator on public.conversation_members;
create policy conversation_members_insert_creator on public.conversation_members
  for insert to authenticated
  with check ((select private.is_conversation_creator(conversation_id)));

drop policy if exists conversation_members_delete_self_or_creator on public.conversation_members;
create policy conversation_members_delete_self_or_creator on public.conversation_members
  for delete to authenticated
  using (
    user_id = (select private.current_facehub_profile_id())
    or exists (
      select 1 from public.conversations c
      where c.id = conversation_members.conversation_id
        and c.created_by = (select private.current_facehub_profile_id())
    )
  );

-- Messages
drop policy if exists messages_read_member on public.messages;
create policy messages_read_member on public.messages
  for select to authenticated
  using ((select private.is_conversation_member(conversation_id)));

drop policy if exists messages_insert_member on public.messages;
create policy messages_insert_member on public.messages
  for insert to authenticated
  with check (
    sender_id = (select private.current_facehub_profile_id())
    and exists (
      select 1 from public.conversation_members cm
      where cm.conversation_id = messages.conversation_id
        and cm.user_id = (select private.current_facehub_profile_id())
    )
  );

drop policy if exists messages_update_sender on public.messages;
create policy messages_update_sender on public.messages
  for update to authenticated
  using (sender_id = (select private.current_facehub_profile_id()))
  with check (sender_id = (select private.current_facehub_profile_id()));

drop policy if exists messages_delete_sender on public.messages;
create policy messages_delete_sender on public.messages
  for delete to authenticated
  using (sender_id = (select private.current_facehub_profile_id()));

-- Calls
drop policy if exists call_sessions_insert_member_caller on public.call_sessions;
create policy call_sessions_insert_member_caller on public.call_sessions
  for insert to authenticated
  with check (
    caller_id = (select private.current_facehub_profile_id())
    and exists (
      select 1 from public.conversations c
      where c.id = call_sessions.conversation_id and c.kind = 'direct'
    )
    and (select count(*) from public.conversation_members cm
         where cm.conversation_id = call_sessions.conversation_id) = 2
    and exists (
      select 1
      from public.conversation_members a
      join public.conversation_members b
        on b.conversation_id = a.conversation_id
      where a.conversation_id = call_sessions.conversation_id
        and a.user_id = (select private.current_facehub_profile_id())
        and b.user_id = call_sessions.callee_id
    )
  );

drop policy if exists call_sessions_read_participants on public.call_sessions;
create policy call_sessions_read_participants on public.call_sessions
  for select to authenticated
  using (
    caller_id = (select private.current_facehub_profile_id())
    or callee_id = (select private.current_facehub_profile_id())
  );

drop policy if exists call_sessions_update_participants on public.call_sessions;
create policy call_sessions_update_participants on public.call_sessions
  for update to authenticated
  using (
    caller_id = (select private.current_facehub_profile_id())
    or callee_id = (select private.current_facehub_profile_id())
  )
  with check (
    caller_id = (select private.current_facehub_profile_id())
    or callee_id = (select private.current_facehub_profile_id())
  );

drop policy if exists call_signals_insert_sender on public.call_signals;
create policy call_signals_insert_sender on public.call_signals
  for insert to authenticated
  with check (
    sender_id = (select private.current_facehub_profile_id())
    and exists (
      select 1 from public.call_sessions c
      where c.id = call_signals.call_id
        and (
          c.caller_id = (select private.current_facehub_profile_id())
          or c.callee_id = (select private.current_facehub_profile_id())
        )
        and c.status in ('ringing', 'accepted')
    )
  );

drop policy if exists call_signals_read_participants on public.call_signals;
create policy call_signals_read_participants on public.call_signals
  for select to authenticated
  using (
    exists (
      select 1 from public.call_sessions c
      where c.id = call_signals.call_id
        and (
          c.caller_id = (select private.current_facehub_profile_id())
          or c.callee_id = (select private.current_facehub_profile_id())
        )
    )
  );
