-- Firebase third-party identity bridge for PeopleHub.
-- REVIEW ONLY: apply through a reviewed migration; not yet applied to production.
-- Firebase JWT must include role=authenticated. auth.jwt()->>'sub' is Firebase UID.
create table if not exists public.firebase_identity_map (
 firebase_uid text primary key,
 profile_id uuid not null unique references public.profiles(id) on delete cascade,
 created_at timestamptz not null default now()
);
alter table public.firebase_identity_map enable row level security;
revoke all on public.firebase_identity_map from anon, authenticated;

create or replace function public.peoplehub_current_profile_id()
returns uuid language sql stable security definer set search_path = ''
as $$ select m.profile_id from public.firebase_identity_map m where m.firebase_uid = (select auth.jwt()->>'sub') limit 1 $$;
revoke all on function public.peoplehub_current_profile_id() from public;
grant execute on function public.peoplehub_current_profile_id() to authenticated;

create or replace function public.peoplehub_ensure_firebase_profile()
returns uuid language plpgsql security definer set search_path = ''
as $$
declare
 v_uid text := auth.jwt()->>'sub';
 v_name text := coalesce(nullif(auth.jwt()->>'name',''), 'New user');
 v_profile_id uuid;
begin
 if v_uid is null or length(v_uid)=0 then raise exception 'Missing Firebase subject'; end if;
 select profile_id into v_profile_id from public.firebase_identity_map where firebase_uid=v_uid;
 if v_profile_id is not null then return v_profile_id; end if;
 v_profile_id := gen_random_uuid();
 insert into public.profiles(id,display_name) values(v_profile_id,left(v_name,80));
 insert into public.firebase_identity_map(firebase_uid,profile_id) values(v_uid,v_profile_id) on conflict(firebase_uid) do nothing;
 select profile_id into v_profile_id from public.firebase_identity_map where firebase_uid=v_uid;
 return v_profile_id;
end $$;
revoke all on function public.peoplehub_ensure_firebase_profile() from public;
grant execute on function public.peoplehub_ensure_firebase_profile() to authenticated;

drop policy if exists profiles_insert_self on public.profiles;
drop policy if exists profiles_update_self on public.profiles;
drop policy if exists profiles_read_authenticated on public.profiles;
create policy profiles_insert_self on public.profiles for insert to authenticated with check(id=(select public.peoplehub_current_profile_id()));
create policy profiles_update_self on public.profiles for update to authenticated using(id=(select public.peoplehub_current_profile_id())) with check(id=(select public.peoplehub_current_profile_id()));
create policy profiles_read_authenticated on public.profiles for select to authenticated using(true);

drop policy if exists posts_delete_self on public.posts;
drop policy if exists posts_insert_self on public.posts;
drop policy if exists posts_read_by_visibility on public.posts;
drop policy if exists posts_update_self on public.posts;
create policy posts_delete_self on public.posts for delete to authenticated using(author_id=(select public.peoplehub_current_profile_id()));
create policy posts_insert_self on public.posts for insert to authenticated with check(author_id=(select public.peoplehub_current_profile_id()));
create policy posts_update_self on public.posts for update to authenticated using(author_id=(select public.peoplehub_current_profile_id())) with check(author_id=(select public.peoplehub_current_profile_id()));
create policy posts_read_by_visibility on public.posts for select to authenticated using(deleted_at is null and (author_id=(select public.peoplehub_current_profile_id()) or visibility='public' or (visibility='friends' and exists(select 1 from public.friendships f where f.status='accepted' and ((f.requester_id=posts.author_id and f.addressee_id=(select public.peoplehub_current_profile_id())) or (f.addressee_id=posts.author_id and f.requester_id=(select public.peoplehub_current_profile_id())))))));

drop policy if exists reactions_delete_self on public.post_reactions;
drop policy if exists reactions_insert_self_on_readable_post on public.post_reactions;
drop policy if exists reactions_read_if_post_readable on public.post_reactions;
drop policy if exists reactions_update_self on public.post_reactions;
create policy reactions_delete_self on public.post_reactions for delete to authenticated using(user_id=(select public.peoplehub_current_profile_id()));
create policy reactions_insert_self_on_readable_post on public.post_reactions for insert to authenticated with check(user_id=(select public.peoplehub_current_profile_id()) and exists(select 1 from public.posts p where p.id=post_reactions.post_id));
create policy reactions_read_if_post_readable on public.post_reactions for select to authenticated using(exists(select 1 from public.posts p where p.id=post_reactions.post_id));
create policy reactions_update_self on public.post_reactions for update to authenticated using(user_id=(select public.peoplehub_current_profile_id())) with check(user_id=(select public.peoplehub_current_profile_id()));

drop policy if exists comments_delete_self on public.post_comments;
drop policy if exists comments_insert_self_on_readable_post on public.post_comments;
drop policy if exists comments_read_if_post_readable on public.post_comments;
drop policy if exists comments_update_self on public.post_comments;
create policy comments_delete_self on public.post_comments for delete to authenticated using(author_id=(select public.peoplehub_current_profile_id()));
create policy comments_insert_self_on_readable_post on public.post_comments for insert to authenticated with check(author_id=(select public.peoplehub_current_profile_id()) and exists(select 1 from public.posts p where p.id=post_comments.post_id));
create policy comments_read_if_post_readable on public.post_comments for select to authenticated using(deleted_at is null and exists(select 1 from public.posts p where p.id=post_comments.post_id));
create policy comments_update_self on public.post_comments for update to authenticated using(author_id=(select public.peoplehub_current_profile_id())) with check(author_id=(select public.peoplehub_current_profile_id()));

drop policy if exists friendships_read_participants on public.friendships;
drop policy if exists friendships_recipient_update on public.friendships;
drop policy if exists friendships_request_self on public.friendships;
create policy friendships_read_participants on public.friendships for select to authenticated using(requester_id=(select public.peoplehub_current_profile_id()) or addressee_id=(select public.peoplehub_current_profile_id()));
create policy friendships_recipient_update on public.friendships for update to authenticated using(addressee_id=(select public.peoplehub_current_profile_id()) and status='pending') with check(addressee_id=(select public.peoplehub_current_profile_id()) and status in('accepted','rejected'));
create policy friendships_request_self on public.friendships for insert to authenticated with check(requester_id=(select public.peoplehub_current_profile_id()) and requester_id<>addressee_id and status='pending');
