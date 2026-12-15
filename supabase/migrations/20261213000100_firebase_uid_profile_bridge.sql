-- PeopleHub Firebase UID -> stable profile UUID bridge.
-- Keeps existing UUID profile IDs and content foreign keys intact.
-- Firebase Third-Party Auth must be enabled and tokens must contain
-- role=authenticated before this migration is useful to app requests.

begin;

alter table public.profiles
  add column if not exists firebase_uid text;

create unique index if not exists profiles_firebase_uid_uidx
  on public.profiles (firebase_uid)
  where firebase_uid is not null;

-- Keep the lookup helper outside the exposed public schema. SECURITY DEFINER
-- is needed to avoid RLS recursion when policies on profiles call this helper.
create schema if not exists private;
revoke all on schema private from public, anon;
grant usage on schema private to authenticated;

create or replace function private.current_profile_id()
returns uuid
language sql
stable
security definer
set search_path = ''
as $$
  select p.id
  from public.profiles as p
  where p.firebase_uid = (select auth.jwt() ->> 'sub')
  limit 1;
$$;

revoke all on function private.current_profile_id() from public, anon;
grant execute on function private.current_profile_id() to authenticated;

-- New Firebase users receive a UUID profile through an invoker-rights function.
-- RLS still governs the insert; no service-role or admin privileges are used.
create or replace function public.ensure_my_profile(p_display_name text default null)
returns uuid
language plpgsql
security invoker
set search_path = ''
as $$
declare
  v_firebase_uid text := auth.jwt() ->> 'sub';
  v_role text := auth.jwt() ->> 'role';
  v_profile_id uuid;
  v_display_name text := coalesce(nullif(btrim(p_display_name), ''), 'PeopleHub member');
begin
  if v_role is distinct from 'authenticated' then
    raise exception 'Authenticated Firebase session required' using errcode = '42501';
  end if;

  if v_firebase_uid is null or length(v_firebase_uid) = 0 then
    raise exception 'Firebase subject claim is missing' using errcode = '42501';
  end if;

  select p.id into v_profile_id
  from public.profiles as p
  where p.firebase_uid = v_firebase_uid;

  if v_profile_id is not null then
    return v_profile_id;
  end if;

  insert into public.profiles (id, firebase_uid, display_name)
  values (gen_random_uuid(), v_firebase_uid, v_display_name)
  on conflict (firebase_uid) do nothing
  returning id into v_profile_id;

  if v_profile_id is null then
    select p.id into v_profile_id
    from public.profiles as p
    where p.firebase_uid = v_firebase_uid;
  end if;

  return v_profile_id;
end;
$$;

revoke all on function public.ensure_my_profile(text) from public, anon;
grant execute on function public.ensure_my_profile(text) to authenticated;

-- Map all existing ownership checks from Supabase auth.users UUIDs to the
-- UUID profile associated with the verified Firebase JWT subject.
do $$
declare
  pol record;
  v_using text;
  v_check text;
  v_roles text;
  v_sql text;
begin
  for pol in
    select schemaname, tablename, policyname, permissive, roles, cmd, qual, with_check
    from pg_policies
    where schemaname = 'public'
      and (coalesce(qual, '') like '%auth.uid()%'
        or coalesce(with_check, '') like '%auth.uid()%')
  loop
    v_using := case when pol.qual is null then null
      else replace(pol.qual, 'auth.uid()', 'private.current_profile_id()') end;
    v_check := case when pol.with_check is null then null
      else replace(pol.with_check, 'auth.uid()', 'private.current_profile_id()') end;

    select string_agg(quote_ident(r), ', ')
      into v_roles
    from unnest(pol.roles) as r;

    execute format('drop policy %I on %I.%I',
      pol.policyname, pol.schemaname, pol.tablename);

    v_sql := format(
      'create policy %I on %I.%I as %s for %s to %s',
      pol.policyname, pol.schemaname, pol.tablename,
      pol.permissive, pol.cmd, coalesce(v_roles, 'public')
    );

    if v_using is not null then
      v_sql := v_sql || format(' using (%s)', v_using);
    end if;
    if v_check is not null then
      v_sql := v_sql || format(' with check (%s)', v_check);
    end if;

    execute v_sql;
  end loop;
end;
$$;

-- Profile creation is permitted only for the Firebase UID in the verified JWT.
drop policy if exists profiles_insert_self on public.profiles;
create policy profiles_insert_self
  on public.profiles
  for insert
  to authenticated
  with check (firebase_uid = (select auth.jwt() ->> 'sub'));

commit;
