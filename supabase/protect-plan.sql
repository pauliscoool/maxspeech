-- Only payments (service role) and the owner may change a plan. Everyone else keeps the plan they have, even
-- when an older app sends its own copy. Apply in the MaxSpeech Supabase SQL editor before selling subscriptions.
create or replace function public.keep_plan_tier() returns trigger
language plpgsql set search_path = '' as $$
begin
  -- The SQL editor has no role in its token, so it passes too.
  if auth.role() <> 'service_role'
     and lower(coalesce(auth.jwt() ->> 'email', '')) <> 'pauldimov5@gmail.com' then
    new.plan_tier := case when tg_op = 'INSERT' then 'free' else old.plan_tier end;
  end if;
  return new;
end $$;

drop trigger if exists keep_plan_tier on public.profiles;
create trigger keep_plan_tier before insert or update on public.profiles
  for each row execute function public.keep_plan_tier();
