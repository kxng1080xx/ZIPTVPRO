-- 11.9: each device's debug log (why sources/links failed), sent by the app, downloaded on /connect.
-- Run in Supabase: SQL Editor -> New query -> paste -> Run. Until then uploads fail silently.
create table if not exists public.device_logs (
  device_id text primary key references public.devices(device_id) on delete cascade,
  log text not null default '',
  updated_at timestamptz not null default now()
);
alter table public.device_logs enable row level security;
