-- ============================================================================
-- MY AI PHONE — schema, ownership rules and Row Level Security
-- Run order matters only for the first migration; it is idempotent-ish on re-run
-- because every object is created with IF NOT EXISTS.
-- ============================================================================

create extension if not exists "pgcrypto";

-- ---------------------------------------------------------------------------
-- profiles
-- ---------------------------------------------------------------------------
create table if not exists public.profiles (
    id uuid primary key references auth.users (id) on delete cascade,
    full_name text,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

alter table public.profiles enable row level security;

drop policy if exists "profiles_select_own" on public.profiles;
create policy "profiles_select_own" on public.profiles
    for select using (auth.uid() = id);

drop policy if exists "profiles_insert_own" on public.profiles;
create policy "profiles_insert_own" on public.profiles
    for insert with check (auth.uid() = id);

drop policy if exists "profiles_update_own" on public.profiles;
create policy "profiles_update_own" on public.profiles
    for update using (auth.uid() = id) with check (auth.uid() = id);

-- ---------------------------------------------------------------------------
-- user_settings (one row per user)
-- ---------------------------------------------------------------------------
create table if not exists public.user_settings (
    user_id uuid primary key references auth.users (id) on delete cascade,
    provider text not null default 'openrouter',
    model_id text,
    model_label text,
    auto_free_model boolean not null default false,
    preferred_free_model text,
    tools_enabled boolean not null default true,
    theme text not null default 'system',
    app_language text not null default 'system',
    voice_language text not null default 'auto',
    tts_enabled boolean not null default false,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint user_settings_provider_chk check (provider in ('openrouter', 'groq')),
    constraint user_settings_theme_chk check (theme in ('system', 'light', 'dark'))
);

alter table public.user_settings enable row level security;

drop policy if exists "user_settings_all_own" on public.user_settings;
create policy "user_settings_all_own" on public.user_settings
    for all using (auth.uid() = user_id) with check (auth.uid() = user_id);

-- ---------------------------------------------------------------------------
-- conversations
-- ---------------------------------------------------------------------------
create table if not exists public.conversations (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
    title text not null default 'New chat',
    provider text not null default 'openrouter',
    model_id text,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create index if not exists conversations_user_updated_idx
    on public.conversations (user_id, updated_at desc);

alter table public.conversations enable row level security;

drop policy if exists "conversations_all_own" on public.conversations;
create policy "conversations_all_own" on public.conversations
    for all using (auth.uid() = user_id) with check (auth.uid() = user_id);

-- ---------------------------------------------------------------------------
-- messages
-- ---------------------------------------------------------------------------
create table if not exists public.messages (
    id uuid primary key default gen_random_uuid(),
    conversation_id uuid not null references public.conversations (id) on delete cascade,
    user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
    role text not null check (role in ('user', 'assistant', 'system', 'tool')),
    content text not null default '',
    action_summary text,
    failed boolean not null default false,
    created_at timestamptz not null default now()
);

create index if not exists messages_conversation_created_idx
    on public.messages (conversation_id, created_at);

alter table public.messages enable row level security;

-- A message can only belong to a conversation the same user owns.
drop policy if exists "messages_select_own" on public.messages;
create policy "messages_select_own" on public.messages
    for select using (
        auth.uid() = user_id
        and exists (
            select 1 from public.conversations c
            where c.id = conversation_id and c.user_id = auth.uid()
        )
    );

drop policy if exists "messages_insert_own" on public.messages;
create policy "messages_insert_own" on public.messages
    for insert with check (
        auth.uid() = user_id
        and exists (
            select 1 from public.conversations c
            where c.id = conversation_id and c.user_id = auth.uid()
        )
    );

drop policy if exists "messages_update_own" on public.messages;
create policy "messages_update_own" on public.messages
    for update using (auth.uid() = user_id) with check (auth.uid() = user_id);

drop policy if exists "messages_delete_own" on public.messages;
create policy "messages_delete_own" on public.messages
    for delete using (auth.uid() = user_id);

-- ---------------------------------------------------------------------------
-- action_logs (audit trail of phone actions the agent performed)
-- ---------------------------------------------------------------------------
create table if not exists public.action_logs (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
    conversation_id uuid references public.conversations (id) on delete set null,
    tool_name text not null,
    arguments jsonb,
    result_summary text,
    success boolean not null default false,
    risk_level text not null default 'safe' check (risk_level in ('safe', 'sensitive')),
    created_at timestamptz not null default now()
);

create index if not exists action_logs_user_created_idx
    on public.action_logs (user_id, created_at desc);

alter table public.action_logs enable row level security;

drop policy if exists "action_logs_all_own" on public.action_logs;
create policy "action_logs_all_own" on public.action_logs
    for all using (auth.uid() = user_id) with check (auth.uid() = user_id);

-- ---------------------------------------------------------------------------
-- updated_at maintenance
-- ---------------------------------------------------------------------------
create or replace function public.touch_updated_at()
returns trigger
language plpgsql
security invoker
set search_path = public
as $$
begin
    new.updated_at = now();
    return new;
end;
$$;

drop trigger if exists conversations_touch on public.conversations;
create trigger conversations_touch
    before update on public.conversations
    for each row execute function public.touch_updated_at();

drop trigger if exists user_settings_touch on public.user_settings;
create trigger user_settings_touch
    before update on public.user_settings
    for each row execute function public.touch_updated_at();

drop trigger if exists profiles_touch on public.profiles;
create trigger profiles_touch
    before update on public.profiles
    for each row execute function public.touch_updated_at();

-- ---------------------------------------------------------------------------
-- new user bootstrap: profile + settings row
-- ---------------------------------------------------------------------------
create or replace function public.handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
    insert into public.profiles (id, full_name)
    values (new.id, coalesce(new.raw_user_meta_data ->> 'full_name', new.raw_user_meta_data ->> 'name'))
    on conflict (id) do nothing;

    insert into public.user_settings (user_id)
    values (new.id)
    on conflict (user_id) do nothing;

    return new;
end;
$$;

drop trigger if exists on_auth_user_created on auth.users;
create trigger on_auth_user_created
    after insert on auth.users
    for each row execute function public.handle_new_user();
