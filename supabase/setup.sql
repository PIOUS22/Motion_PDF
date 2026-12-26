-- Motion Pdf server setup. Paste this whole file into Supabase > SQL Editor and press Run.
-- It is safe to run again.

create table if not exists public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  email text not null default '',
  full_name text not null default '',
  display_name text not null default '',
  country text not null default '',
  education text not null default '',
  institution text not null default '',
  field text not null default '',
  photo text not null default '',
  setup_done boolean not null default false,
  verified boolean not null default false,
  is_admin boolean not null default false,
  suspended boolean not null default false,
  plan text not null default 'free',
  created_at timestamptz not null default now(),
  last_active timestamptz not null default now()
);

create table if not exists public.user_data (
  user_id uuid not null default auth.uid() references auth.users(id) on delete cascade,
  kind text not null,
  data jsonb not null default '{}',
  updated_at timestamptz not null default now(),
  primary key (user_id, kind)
);

create table if not exists public.devices (
  user_id uuid not null default auth.uid() references auth.users(id) on delete cascade,
  device_id text not null,
  name text not null default '',
  kind text not null default 'Phone',
  last_seen timestamptz not null default now(),
  revoked boolean not null default false,
  primary key (user_id, device_id)
);

create table if not exists public.feedback (
  id bigint generated always as identity primary key,
  user_id uuid default auth.uid() references auth.users(id) on delete cascade,
  kind text not null default 'feedback',
  title text not null,
  message text not null default '',
  status text not null default 'New',
  created_at timestamptz not null default now()
);

create table if not exists public.announcements (
  id bigint generated always as identity primary key,
  title text not null,
  message text not null default '',
  published boolean not null default false,
  created_at timestamptz not null default now()
);

create table if not exists public.activity (
  user_id uuid not null references auth.users(id) on delete cascade,
  day date not null default current_date,
  features jsonb not null default '{}',
  primary key (user_id, day)
);

-- every new account gets a profile, kept in step with its email
create or replace function public.copy_user() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  insert into profiles (id, email, full_name, display_name, verified)
  values (new.id, coalesce(new.email, ''),
          coalesce(new.raw_user_meta_data->>'full_name', new.raw_user_meta_data->>'name', ''),
          split_part(coalesce(new.raw_user_meta_data->>'full_name', new.raw_user_meta_data->>'name', ''), ' ', 1),
          new.email_confirmed_at is not null)
  on conflict (id) do update set email = excluded.email, verified = excluded.verified;
  return new;
end $$;

drop trigger if exists on_user_change on auth.users;
create trigger on_user_change after insert or update of email, email_confirmed_at on auth.users
  for each row execute function public.copy_user();

-- true when the signed-in person may use their data: not suspended, and past two-step if it is on
create or replace function public.allowed() returns boolean
language sql stable security definer set search_path = public as $$
  select exists (select 1 from profiles where id = auth.uid() and not suspended)
    and (auth.jwt()->>'aal' = 'aal2'
         or not exists (select 1 from auth.mfa_factors f where f.user_id = auth.uid() and f.status = 'verified'))
$$;

create or replace function public.is_admin() returns boolean
language sql stable security definer set search_path = public as $$
  select public.allowed() and exists (select 1 from profiles where id = auth.uid() and is_admin)
$$;

alter table public.profiles enable row level security;
alter table public.user_data enable row level security;
alter table public.devices enable row level security;
alter table public.feedback enable row level security;
alter table public.announcements enable row level security;
alter table public.activity enable row level security;

drop policy if exists own_profile_read on public.profiles;
create policy own_profile_read on public.profiles for select to authenticated using (id = auth.uid());
drop policy if exists own_profile_write on public.profiles;
create policy own_profile_write on public.profiles for update to authenticated
  using (id = auth.uid() and public.allowed()) with check (id = auth.uid());

-- people may change only these columns; admin rights and plan cannot be self-assigned
revoke insert, update, delete on public.profiles from anon, authenticated;
grant update (full_name, display_name, country, education, institution, field, photo, setup_done)
  on public.profiles to authenticated;

drop policy if exists own_data on public.user_data;
create policy own_data on public.user_data for all to authenticated
  using (user_id = auth.uid() and public.allowed()) with check (user_id = auth.uid() and public.allowed());

drop policy if exists own_devices on public.devices;
create policy own_devices on public.devices for all to authenticated
  using (user_id = auth.uid() and public.allowed()) with check (user_id = auth.uid() and public.allowed());

drop policy if exists send_feedback on public.feedback;
create policy send_feedback on public.feedback for insert to authenticated
  with check (user_id = auth.uid() and status = 'New' and public.allowed());
drop policy if exists admin_feedback on public.feedback;
create policy admin_feedback on public.feedback for select to authenticated using (public.is_admin());
drop policy if exists admin_feedback_status on public.feedback;
create policy admin_feedback_status on public.feedback for update to authenticated using (public.is_admin());

drop policy if exists read_published on public.announcements;
create policy read_published on public.announcements for select to authenticated
  using (published or public.is_admin());
drop policy if exists admin_announce on public.announcements;
create policy admin_announce on public.announcements for insert to authenticated with check (public.is_admin());
drop policy if exists admin_announce_edit on public.announcements;
create policy admin_announce_edit on public.announcements for update to authenticated using (public.is_admin());

-- records that the person used the app today; feature counts are sent only if they allow analytics
create or replace function public.ping(counts jsonb default '{}') returns void
language plpgsql security definer set search_path = public as $$
begin
  if auth.uid() is null then return; end if;
  update profiles set last_active = now() where id = auth.uid();
  insert into activity (user_id, features) values (auth.uid(), counts)
  on conflict (user_id, day) do update set features = (
    select coalesce(jsonb_object_agg(key, total), '{}') from (
      select key, sum(value::int) as total from (
        select * from jsonb_each_text(activity.features)
        union all select * from jsonb_each_text(excluded.features)
      ) all_counts group by key
    ) summed
  );
end $$;

create or replace function public.delete_me() returns void
language plpgsql security definer set search_path = public as $$
begin
  if not public.allowed() then raise exception 'Not allowed'; end if;
  delete from auth.users where id = auth.uid();
end $$;

-- admin functions: account details only, never notes or PDFs
create or replace function public.admin_users() returns table (
  id uuid, name text, email text, joined timestamptz, verified boolean, plan text, suspended boolean)
language plpgsql security definer set search_path = public as $$
begin
  if not public.is_admin() then raise exception 'Owner only'; end if;
  return query select p.id, p.full_name, p.email, p.created_at, p.verified, p.plan, p.suspended
    from profiles p order by p.created_at desc limit 500;
end $$;

create or replace function public.admin_set(target uuid, set_suspended boolean, set_plan text) returns void
language plpgsql security definer set search_path = public as $$
begin
  if not public.is_admin() then raise exception 'Owner only'; end if;
  if target = auth.uid() and set_suspended then raise exception 'You cannot suspend yourself'; end if;
  update profiles set suspended = set_suspended, plan = set_plan where id = target;
end $$;

create or replace function public.admin_stats() returns json
language plpgsql security definer set search_path = public as $$
begin
  if not public.is_admin() then raise exception 'Owner only'; end if;
  return json_build_object(
    'registered', (select count(*) from profiles),
    'daily', (select count(*) from activity where day = current_date),
    'monthly', (select count(distinct user_id) from activity where day > current_date - 30),
    'new_week', (select count(*) from profiles where created_at > now() - interval '7 days'),
    'verified', (select count(*) from profiles where verified),
    'premium', (select count(*) from profiles where plan = 'premium'),
    'growth', (select json_agg(n order by m) from (
        select m, (select count(*) from profiles where created_at < date_trunc('month', now()) - (m || ' months')::interval + interval '1 month') as n
        from generate_series(0, 5) m) g),
    'dau', (select json_agg(n order by d) from (
        select d, (select count(*) from activity where day = current_date - d) as n from generate_series(0, 6) d) x),
    'retention', (select coalesce(round(100.0 * count(*) filter (where last_active > now() - interval '7 days') / nullif(count(*), 0)), 0)
        from profiles where created_at < now() - interval '30 days'),
    'features', (select coalesce(json_agg(key order by total desc), '[]') from (
        select key, sum(value::int) as total from activity, jsonb_each_text(features)
        where day > current_date - 30 group by key) f)
  );
end $$;

revoke execute on function public.ping(jsonb), public.delete_me(), public.admin_users(),
  public.admin_set(uuid, boolean, text), public.admin_stats() from public, anon;
grant execute on function public.ping(jsonb), public.delete_me(), public.admin_users(),
  public.admin_set(uuid, boolean, text), public.admin_stats() to authenticated;

-- private storage for PDF files: each person sees only their own folder
insert into storage.buckets (id, name, public) values ('pdfs', 'pdfs', false) on conflict (id) do nothing;
drop policy if exists own_files on storage.objects;
create policy own_files on storage.objects for all to authenticated
  using (bucket_id = 'pdfs' and (storage.foldername(name))[1] = auth.uid()::text and public.allowed())
  with check (bucket_id = 'pdfs' and (storage.foldername(name))[1] = auth.uid()::text and public.allowed());

-- AFTER you have created your own account in the app, make it the owner by running this line
-- with your email:
--   update public.profiles set is_admin = true where email = 'you@example.com';
