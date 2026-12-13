# Supabase backend setup

MY AI PHONE uses one Supabase project for authentication, storage of user data, and as a
secure AI gateway. Provider API keys never leave the server.

```
Android app ──(anon key + user JWT)──► Supabase Auth / PostgREST / Edge Functions ──► OpenRouter, Groq
```

## 1. Project and keys

1. Create a project at <https://supabase.com/dashboard> (Free plan is fine; the
   reference deployment for this repo is in `eu-west-1`).
2. Copy from **Project Settings → API**:
   * **Project URL** → `MYAI_SUPABASE_URL`
   * **anon / publishable key** → `MYAI_SUPABASE_ANON_KEY`
3. Put both into `gradle.properties` (or pass with `-P`, or use `local.properties`).
   These are safe to publish: Row Level Security decides what the key can read.

Never put the `service_role` key or a provider key in the app.

## 2. Database schema and RLS

Run [`supabase/migrations/0001_init.sql`](../supabase/migrations/0001_init.sql) in the
SQL editor (or `supabase db push`). It creates:

| Table | Purpose | Policy |
| --- | --- | --- |
| `profiles` | display name | own row only |
| `user_settings` | provider, model, free-model preference, theme, language, voice | own row only |
| `conversations` | chat threads | own rows (`auth.uid() = user_id`) |
| `messages` | chat turns | own rows **and** parent conversation must be owned |
| `action_logs` | audit trail of executed phone tools | own rows |

A trigger (`handle_new_user`) creates the profile and settings row on signup, and
`touch_updated_at` keeps `updated_at` correct.

Verify RLS from the SQL editor:

```sql
select c.relname as table_name, c.relrowsecurity as rls
from pg_class c join pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relkind = 'r' order by 1;

select tablename, policyname, cmd from pg_policies
where schemaname = 'public' order by 1, 2;
```

Negative test with the anon key (should return `[]`, never other users' rows):

```bash
curl -s "$SUPABASE_URL/rest/v1/conversations?select=*" \
  -H "apikey: $ANON_KEY" -H "Authorization: Bearer $ANON_KEY"
```

## 3. Edge Functions

Three functions live in [`supabase/functions`](../supabase/functions):

| Function | What it does |
| --- | --- |
| `ai-chat` | Authenticated AI gateway. Validates and forwards chat completions, streams SSE tokens, accumulates tool calls, maps provider errors (401 → auth, 429 → rate limit, 404 → model unavailable) |
| `ai-models` | Fetches the live OpenRouter/Groq catalogs and normalises pricing + capabilities. Free status comes only from real price metadata (OpenRouter) or an operator allowlist (Groq) |
| `delete-account` | Deletes the caller's auth user with the service-role key; cascades remove all their rows |

Deploy with the CLI:

```bash
supabase login
supabase link --project-ref <your-ref>
supabase functions deploy ai-chat --no-verify-jwt=false
supabase functions deploy ai-models
supabase functions deploy delete-account
```

or paste each `index.ts` into **Dashboard → Edge Functions → Deploy new function**
(slug must match the folder name; keep JWT verification on).

All three are dependency-free Deno scripts using only `fetch`, so they deploy without a
bundler step.

## 4. Secrets

Set these in **Dashboard → Edge Functions → Secrets** (or
`supabase secrets set OPENROUTER_API_KEY=...`):

| Secret | Required | Meaning |
| --- | --- | --- |
| `OPENROUTER_API_KEY` | for OpenRouter chat | Server-side key. The models endpoint is public, so the catalog loads even without it |
| `GROQ_API_KEY` | for Groq | Server-side key. Without it the Groq catalog returns a clear configuration error |
| `GROQ_FREE_MODELS` | optional | Comma-separated model IDs you have verified as free on your Groq plan, e.g. `llama-3.1-8b-instant,llama-3.3-70b-versatile`. Only these get the FREE flag |

`SUPABASE_URL`, `SUPABASE_ANON_KEY` and `SUPABASE_SERVICE_ROLE_KEY` are injected by the
platform; do not set them yourself.

After adding a secret, redeploy or wait for the function to pick up the new environment
(Supabase restarts functions on secret change).

## 5. Auth settings

* Email provider enabled, **Confirm email** on (recommended).
* Site URL can stay `http://localhost:3000`; the Android app does not use redirects.
* Password reset emails use the default template. The link opens a browser page; after
  resetting, return to the app and sign in.
* If email confirmation is disabled for testing, signup returns a session immediately
  and the app goes straight to setup.

## 6. Verifying the gateway

```bash
# 1. get a user token
TOKEN=$(curl -s "$SUPABASE_URL/auth/v1/token?grant_type=password" \
  -H "apikey: $ANON_KEY" -H "content-type: application/json" \
  -d '{"email":"you@example.com","password":"your-password"}' | python3 -c 'import sys,json;print(json.load(sys.stdin)["access_token"])')

# 2. model catalog
curl -s "$SUPABASE_URL/functions/v1/ai-models?provider=openrouter" \
  -H "Authorization: Bearer $TOKEN" -H "apikey: $ANON_KEY" | head -c 400

# 3. one chat turn (non-streaming)
curl -s "$SUPABASE_URL/functions/v1/ai-chat" \
  -H "Authorization: Bearer $TOKEN" -H "apikey: $ANON_KEY" \
  -H "content-type: application/json" \
  -d '{"provider":"openrouter","model":"openrouter/free","messages":[{"role":"user","content":"Say hello in Amharic"}]}'
```

Expected: a JSON reply with `content`, or `{"error":{"kind":...}}` explaining exactly
what is missing.

## 7. Free-model policy (read this)

* **OpenRouter** publishes per-token prices. A model is shown as FREE only when prompt
  **and** completion prices are exactly `0` (and per-request price is zero when
  published). `openrouter/free` is included as OpenRouter's own free router.
* **Groq** publishes no per-model pricing in its API, so the app never guesses. The FREE
  filter exists only when `GROQ_FREE_MODELS` is configured.
* Availability and limits change without notice. If a free model starts failing, the app
  reports the provider error and leaves your selection untouched.

## 8. Maintenance

* Free Supabase projects pause after a week of inactivity; the app shows a network/auth
  error and you can restore the project from the dashboard.
* Rotate provider keys by updating the secret — no app rebuild needed.
* To wipe all data: Dashboard → Table editor, or delete the project.
