-- Enable Postgres Changes delivery for direct messages and call state/signals.
-- RLS remains the authorization boundary; publication membership alone grants no row access.
do $migration$
declare
  target_table text;
begin
  foreach target_table in array array['messages', 'call_sessions', 'call_signals']
  loop
    if not exists (
      select 1
      from pg_publication_tables
      where pubname = 'supabase_realtime'
        and schemaname = 'public'
        and tablename = target_table
    ) then
      execute format('alter publication supabase_realtime add table public.%I', target_table);
    end if;
  end loop;
end
$migration$;
