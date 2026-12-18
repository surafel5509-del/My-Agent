# Architecture

## Layers

```
ui/            Activities + XML views (ViewBinding). No business logic.
agent/         AssistantController (app-scoped state machine), AgentEngine (tool loop),
               SystemPrompts, AgentEvent stream.
ai/            Provider/ModelCatalog models, EdgeClient (SSE + JSON), LocalGateway (direct to
               provider with a user key), RoutingGateway, SseParser, free-model rules.
data/remote/   SupabaseConfig, SupabaseAuth (GoTrue), SessionStore, Http (OkHttp + kotlinx JSON).
data/local/    Room: conversations, messages, action_logs.
data/repo/     ConversationRepository (local-first), CloudRepository (PostgREST mirror),
               ModelRepository (10-minute cache), AccountSync (restore settings/history).
phone/         ToolRuntime allowlist, ToolDefinition/Schemas/ToolValidator,
               PhoneActionManager, ScreenController, action modules, Permissions.
service/       ScreenAccessService (AccessibilityService), FloatingAssistantService (overlay).
voice/         SpeechInput (STT + language probing), SpeechOutput (TTS).
core/          Prefs, AppError taxonomy, Log (redacting), ServiceLocator.
```

Design decisions worth knowing:

* **No Compose** — the target is an Android 8 phone; XML views + ViewBinding have lower
  memory/startup cost and avoid the Compose runtime on API 26.
* **No DI framework** — `ServiceLocator` builds the handful of singletons once; no
  reflection graph at startup.
* **No wrapper jar committed** — CI uses the Gradle distribution directly
  (`gradle/actions/setup-gradle`), which keeps the repo free of binaries.
* **Local-first storage** — Room is the source of truth for the UI; Supabase is a
  best-effort mirror, so the app still shows history offline.

## The agent loop (v2)

`AgentEngine.run()` implements:

```
system prompt (language, honesty rules, tools, screen context)
+ last N history messages
+ user message
        │
        ▼
EdgeClient.stream() ──► ai-chat ──► provider (SSE)
        │                                   │
        │◄──────── text deltas ─────────────┘
        │◄──── tool_calls (final event) ────┘
        ▼
no tool calls? ──► Completed(text)
        │
        ▼
for each tool call:
   find() in allowlist ──► unknown? return "not available" to model
   ToolValidator.validate() ──► invalid args? return error to model
   sensitive? ──► emit AwaitingConfirmation, wait for user tap
   execute() ──► ToolResult(success, verified message)
   append role=tool message with SUCCESS/FAILED
        │
        └──► loop (max 5 steps) ──► final explanation
```

Tool output is what the model sees, so the model cannot claim success that did not
happen: failed and declined results are explicit `FAILED:` / `USER DECLINED:` strings.

Four v2 properties make the loop dependable rather than merely functional:

| Property | Behaviour |
| --- | --- |
| **Context budget** (`ContextBudget`) | History is trimmed newest-first to ~24k chars (~6k tokens). An assistant `tool_calls` message is never separated from its `tool` results, and a prompt never starts with an orphan tool result. |
| **Bounded retry** | Network/timeout/5xx failures are retried twice with backoff — but only if no text has reached the user yet, so streamed output can never be duplicated. |
| **Duplicate suppression** | A repeated `(tool, arguments)` pair inside one turn is answered with `DUPLICATE:` instead of being executed again; this kills the most common agent loop. |
| **Landing prompt** | On the last allowed step a system message instructs the model to answer with what it has, and the UI shows `Step n/m` telemetry. |

## Two transports, one interface

`AgentEngine` only knows `AiGateway`. `RoutingGateway` chooses per request:

```
Provider.current() has a saved key?  ──yes──►  LocalGateway ──► openrouter.ai / api.groq.com
                │                                   (user's key, device only)
                no
                ▼
        EdgeClient ──► ai-chat Edge Function ──► provider (app's server-side key)
```

Model catalogs follow the same rule, so a saved Groq key lets the model list load even
when the server has no Groq secret. Both paths share the same wire types, the same
streaming parser contract and the same error taxonomy, so the UI cannot tell them apart
except by the label shown in Settings.

## Adding a phone tool

1. Add a `ToolDefinition` in the relevant `phone/actions/*Tools.kt` file:
   * JSON schema via `Schemas.*`
   * `risk = RiskLevel.SAFE` or `SENSITIVE` (SENSITIVE forces confirmation)
   * `summarize` for the confirmation sentence
   * `execute` returning `ToolResult` — verify the effect and report honestly
2. Register it in `PhoneActionManager.tools`.
3. Add a Robolectric/JVM test for validation and a case in `ToolValidatorTest` if the
   schema is interesting.

Nothing else is needed: the tool appears in `specs()` for the model and in the audit log.

## Error taxonomy

`ErrorKind` drives UI recovery buttons:

| kind | UI action |
| --- | --- |
| `NETWORK`, `TIMEOUT` | retry |
| `AUTH` | sign in again |
| `RATE_LIMIT`, `MODEL_UNAVAILABLE` | open the model picker |
| `CONFIG` | open settings (explains which secret is missing) |
| `PERMISSION`, `UNSUPPORTED` | open the relevant settings page |
| `CANCELLED` | silent |

Edge Functions return `{ "error": { "kind", "message", "detail" } }` so the client maps
provider failures without parsing vendor strings.

## Streaming details

* The Android client reads SSE line by line and cancels the OkHttp call when the coroutine
  is cancelled (Stop button) or the bubble is dismissed.
* `ai-chat` forwards content deltas immediately and accumulates `tool_calls` fragments,
  emitting them once at the end, so tool execution is never half-parsed.
* Tool-deciding turns and plain chat turns use the same streaming path.

## Extending to new providers

Add the provider id to `Provider`, the upstream URL map in `ai-chat`, and the catalog
normaliser in `ai-models`. The client already treats catalogs generically.

## Agent Mode layer (autonomous tasks)

```
ui/agent/AgentActivity ── observes ──► AgentTaskRunner.state (StateFlow)
                                            │
        ┌───────────────────────────────────┼────────────────────────────┐
        ▼                                   ▼                            ▼
  AgentPlanner (LLM)                 AgentEngine (per step)      AgentRepository
  JSON plan + fallback               tool loop + confirm gate    tasks/steps/approvals/
        │                                   │                    logs/memory/integrations
        ▼                                   ▼                            │
  agent/plan/* pure logic        CompositeToolRuntime                   ▼
  (approval, safety, retry,      ├─ PhoneActionManager (allowlist)   Supabase PostgREST
   idempotency)                  └─ MCP tools ─► McpClient ─► Edge Function `agent-mcp`
                                                                  └─► Composio MCP (GitHub, Gmail)
```

Why this shape:

* **One step = one AgentEngine run.** The existing v2 loop already handles tool choice,
  validation, confirmation, retries and honest reporting. Wrapping it per step means
  Agent Mode inherits all of that instead of re-implementing it, and each step has its
  own verifiable output.
* **Pure-logic modules are separate from Android.** `agent/plan/*` has no Context, so
  planning, permission levels, prompt fencing, retry and idempotency are unit-tested on
  the JVM.
* **Durability lives in Supabase, not in memory.** Steps are written before the next
  one starts, so `Resume last` can continue after the app is killed. The runner never
  runs work in the background: when the process dies, the task is simply resumable.
* **The device never holds the Composio key.** It stores only its own MCP URL (a
  user-scoped value) and calls the Edge Function with the user JWT; the function
  allowlists MCP hosts, derives the user from the JWT and rate-limits per user.
* **External text is data.** Step outputs from GitHub/Gmail are fenced before they are
  put back into the model's context for the next step.
