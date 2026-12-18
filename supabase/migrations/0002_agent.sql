-- MY AI PHONE — autonomous agent schema (additive; existing chat tables untouched).
-- Every table is user-owned and protected by RLS via auth.uid().

-- ---------------------------------------------------------------------------
-- Projects: a durable container for a goal, its repos and its memory scope.
-- ---------------------------------------------------------------------------
create table if not exists public.agent_projects (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references auth.users (id) on delete cascade,
    name text not null check (char_length(name) between 1 and 120),
    description text not null default '',
    goals text not null default '',
    repositories jsonb not null default '[]'::jsonb,
    notes text not null default '',
    status text not null default 'active' check (status in ('active', 'paused', 'completed', 'archived')),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

-- ---------------------------------------------------------------------------
-- Tasks: one user goal, planned into steps, resumable after app restarts.
-- ---------------------------------------------------------------------------
create table if not exists public.agent_tasks (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references auth.users (id) on delete cascade,
    project_id uuid references public.agent_projects (id) on delete set null,
    objective text not null check (char_length(objective) between 1 and 4000),
    plan jsonb not null default '[]'::jsonb,
    status text not null default 'planning'
        check (status in ('planning', 'running', 'waiting_approval', 'paused', 'completed', 'partial', 'failed', 'cancelled')),
    current_step integer not null default 0,
    result_summary text,
    error text,
    provider text,
    model text,
    idempotency_key text not null,
    started_at timestamptz,
    finished_at timestamptz,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (user_id, idempotency_key)
);

-- ---------------------------------------------------------------------------
-- Steps: ordered execution units with their own state and output.
-- ---------------------------------------------------------------------------
create table if not exists public.agent_task_steps (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references auth.users (id) on delete cascade,
    task_id uuid not null references public.agent_tasks (id) on delete cascade,
    "index" integer not null,
    title text not null,
    detail text not null default '',
    tool_hint text,
    status text not null default 'pending'
        check (status in ('pending', 'running', 'completed', 'failed', 'skipped', 'waiting_approval')),
    output text,
    error text,
    attempts integer not null default 0,
    started_at timestamptz,
    finished_at timestamptz,
    created_at timestamptz not null default now(),
    unique (task_id, "index")
);

-- ---------------------------------------------------------------------------
-- Approvals: Level 2/3 actions waiting for a human decision.
-- ---------------------------------------------------------------------------
create table if not exists public.agent_approvals (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references auth.users (id) on delete cascade,
    task_id uuid references public.agent_tasks (id) on delete cascade,
    step_id uuid references public.agent_task_steps (id) on delete cascade,
    level smallint not null check (level in (2, 3)),
    tool_name text not null,
    integration text not null default 'phone',
    summary text not null,
    arguments_preview jsonb not null default '{}'::jsonb,
    target text,
    expected_result text,
    status text not null default 'pending' check (status in ('pending', 'approved', 'rejected', 'expired')),
    decided_at timestamptz,
    created_at timestamptz not null default now()
);

-- ---------------------------------------------------------------------------
-- Execution log: what actually happened, never secrets.
-- ---------------------------------------------------------------------------
create table if not exists public.agent_execution_logs (
    id bigserial primary key,
    user_id uuid not null references auth.users (id) on delete cascade,
    task_id uuid references public.agent_tasks (id) on delete cascade,
    step_index integer,
    tool_name text,
    integration text not null default 'phone',
    status text not null check (status in ('started', 'succeeded', 'failed', 'denied', 'rejected')),
    summary text not null default '',
    duration_ms integer,
    created_at timestamptz not null default now()
);

-- ---------------------------------------------------------------------------
-- Memory: per-user, per-project facts. Never secrets (enforced in app layer).
-- ---------------------------------------------------------------------------
create table if not exists public.agent_memory (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references auth.users (id) on delete cascade,
    project_id uuid references public.agent_projects (id) on delete cascade,
    kind text not null check (kind in ('preference', 'fact', 'decision', 'checkpoint', 'repository', 'note')),
    key text not null default '',
    value text not null check (char_length(value) <= 4000),
    source text not null default 'user',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

-- ---------------------------------------------------------------------------
-- Connected integrations: status only. The MCP URL is a per-user capability.
-- ---------------------------------------------------------------------------
create table if not exists public.connected_integrations (
    user_id uuid not null references auth.users (id) on delete cascade,
    provider text not null check (provider in ('github', 'gmail')),
    status text not null default 'disconnected' check (status in ('connected', 'disconnected', 'error')),
    account_label text,
    mcp_url text,
    last_error text,
    last_checked_at timestamptz,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    primary key (user_id, provider)
);

-- ---------------------------------------------------------------------------
-- Indexes
-- ---------------------------------------------------------------------------
create index if not exists agent_tasks_user_created_idx on public.agent_tasks (user_id, created_at desc);
create index if not exists agent_tasks_status_idx on public.agent_tasks (user_id, status);
create index if not exists agent_steps_task_idx on public.agent_task_steps (task_id, "index");
create index if not exists agent_approvals_pending_idx on public.agent_approvals (user_id, status);
create index if not exists agent_logs_task_idx on public.agent_execution_logs (task_id, created_at desc);
create index if not exists agent_memory_user_idx on public.agent_memory (user_id, kind);
create index if not exists agent_projects_user_idx on public.agent_projects (user_id, updated_at desc);

-- ---------------------------------------------------------------------------
-- updated_at triggers (reuse the existing helper from 0001_init.sql)
-- ---------------------------------------------------------------------------
do $$
declare t text;
begin
    foreach t in array array['agent_projects', 'agent_tasks', 'agent_memory', 'connected_integrations']
    loop
        execute format('drop trigger if exists %I_touch on public.%I', t, t);
        execute format(
            'create trigger %I_touch before update on public.%I for each row execute function public.touch_updated_at()',
            t, t
        );
    end loop;
end $$;

-- ---------------------------------------------------------------------------
-- Row Level Security: owner-only on every table, no cross-user reads.
-- ---------------------------------------------------------------------------
alter table public.agent_projects enable row level security;
alter table public.agent_tasks enable row level security;
alter table public.agent_task_steps enable row level security;
alter table public.agent_approvals enable row level security;
alter table public.agent_execution_logs enable row level security;
alter table public.agent_memory enable row level security;
alter table public.connected_integrations enable row level security;

do $$
declare
    t text;
begin
    foreach t in array array[
        'agent_projects', 'agent_tasks', 'agent_task_steps',
        'agent_approvals', 'agent_execution_logs', 'agent_memory',
        'connected_integrations'
    ]
    loop
        execute format('drop policy if exists %I_select on public.%I', t, t);
        execute format('drop policy if exists %I_insert on public.%I', t, t);
        execute format('drop policy if exists %I_update on public.%I', t, t);
        execute format('drop policy if exists %I_delete on public.%I', t, t);

        execute format('create policy %I_select on public.%I for select using (auth.uid() = user_id)', t, t);
        execute format('create policy %I_insert on public.%I for insert with check (auth.uid() = user_id)', t, t);
        execute format('create policy %I_update on public.%I for update using (auth.uid() = user_id) with check (auth.uid() = user_id)', t, t);
        execute format('create policy %I_delete on public.%I for delete using (auth.uid() = user_id)', t, t);
    end loop;
end $$;

-- Steps must also belong to the same owner as their task.
drop policy if exists agent_steps_task_owner on public.agent_task_steps;
create policy agent_steps_task_owner on public.agent_task_steps
    for all using (
        exists (
            select 1 from public.agent_tasks t
            where t.id = agent_task_steps.task_id and t.user_id = auth.uid()
        )
    ) with check (
        exists (
            select 1 from public.agent_tasks t
            where t.id = agent_task_steps.task_id and t.user_id = auth.uid()
        )
    );
