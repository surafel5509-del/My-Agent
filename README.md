# MY AI PHONE

**A voice-first Android assistant with real screen awareness, a floating assistant that
works over other apps, an allowlisted phone-action toolkit, and a secure Supabase AI
gateway for OpenRouter and Groq.**

Built to run on **Android 8.0 (API 26)** and **8.1 (API 27)** as well as newer
releases, with a deliberately small dependency set and no Compose runtime (verified
XML views), because the target device is an older phone.

<p align="center">
  <img src="docs/screens/hero.png" alt="MY AI PHONE" width="720">
</p>

## Current status (verified, not aspirational)

| Item | State |
| --- | --- |
| Compile | **Green** — `:app:assembleDebug` and `:app:assembleRelease` both succeed in GitHub Actions |
| Unit tests | **Green** — JVM + Robolectric suites at SDK 26 and 27 (`docs/TESTING.md`) |
| APK | Produced by every CI run as the `my-ai-phone-apk` artifact and signature-checked with `apksigner` |
| Emulator launch | Automated API 26 emulator job exists but did not complete a boot on the hosted runner — verify item 1 of the device checklist on your phone |
| Database | Migration `0001_init.sql` applied; RLS enabled and verified on all five tables |
| Edge Functions | `ai-models`, `ai-chat`, `delete-account` deployed (v1) on project `jalsglwgpibndemurkmv` |
| AI replies | **Needs your keys** — add `OPENROUTER_API_KEY` / `GROQ_API_KEY` as function secrets |
| On-device voice & screen actions | Implemented; needs your phone (permission prompts, installed speech service) |

See [docs/TESTING.md](docs/TESTING.md) for the exact list of what has been executed and
what is a documented manual checklist.

## On-device mode (offline, no backend)

A second, fully offline path now ships alongside the online assistant:

| Piece | What it is | Status |
| --- | --- | --- |
| **On-device AI** screen (Jetpack Compose, Material 3, dark/light) | Model status, checksum, load/unload, live offline assistant | implemented, CI-compiled |
| Needle 3 runtime | `com.cactus.CactusJNI` bound to the official Cactus engine symbols + `libcactus_engine.so` packaging | implemented; engine/weights are fetched by a manual workflow |
| Conversation | deterministic local templates + dialogue state (no second model, no cloud) | implemented, unit-tested |
| Intent / tool calls | Needle 3 → allowlisted `ToolRuntime` with schema checks and level-3 confirmations | implemented, unit-tested; needs a real model to run |
| Memory | Room `local_memory`, cosine search with Needle embeddings, keyword fallback | implemented, unit-tested |

Enter it from the login screen (**Continue offline — no account**) or from the chat
toolbar (**On-device AI**). Nothing on that screen calls a cloud API.

Honest limits, in the app and in [docs/ONDEVICE.md](docs/ONDEVICE.md):

* the normal push APK has no model; the tag-triggered workflow
  `On-device APK (Needle 3 + Cactus engine)` builds one that **does** contain the
  official, checksum-verified `needle3.cact` (artifact `my-ai-phone-ondevice-apk`, ~54 MB);
* upstream publishes the Android engine as a **static** library, so `libcactus_engine.so`
  is not in that APK yet — the NDK link is the one remaining M2 step
  (`docs/ONDEVICE.md` §4);
* x86 emulators cannot run the engine (official Android builds are arm64-v8a,
  armeabi-v7a, riscv64);
* the engine's response field names are not documented upstream, so the parser is
  defensive and surfaces raw output instead of inventing an answer;
* no inference has been executed on hardware yet — the app reports
  `NOT_INSTALLED` / `RUNTIME_UNAVAILABLE` until it can actually run.


---

## What it does

| Area | Implemented behaviour |
| --- | --- |
| **AI chat** | Streaming replies, Markdown rendering, copy/retry/stop, timestamps, per-conversation memory, rename/delete, local-first history mirrored to Supabase |
| **Providers** | OpenRouter and Groq, dynamic model catalogs from their official APIs, search, refresh, real pricing metadata, verified **FREE MODELS** flow, plus optional bring-your-own-key stored encrypted on the device |
| **Floating assistant** | Draggable bubble above other apps (`TYPE_APPLICATION_OVERLAY`), expandable panel with mic, text input, replies, in-panel confirmations, foreground service + notification, remembers the last conversation |
| **Voice** | Google `SpeechRecognizer` in English and Amharic with language-capability probing, optional review-before-send, TTS replies, graceful fallbacks |
| **Screen understanding** | User-enabled `AccessibilityService`: reads visible text/elements, taps, types, scrolls, Back/Home/Recents, notifications; password and secure windows are never read |
| **Phone toolkit** | 30+ allowlisted tools: apps, settings pages, volume/ringer, Wi-Fi/Bluetooth (with API-level fallbacks), flashlight, brightness, alarms, timers, dialer, calls (confirmed), SMS draft, contacts, calendar |
| **Backend** | Supabase Auth (email/password, verification, reset), Postgres schema with RLS on every table, Edge Functions as the AI gateway, account deletion |
| **Agent core** | Plan → act → verify loop with a token-budgeted context window, bounded retry of transient failures, duplicate-call suppression, a hard step budget with a landing prompt, and step telemetry in the UI |
| **Design** | Material 3 dark/light/system themes, gradient bubbles with an assistant avatar, animated typing dots, suggestion chips, jump-to-latest FAB, rounded cards and error banners with recovery actions |
| **Languages** | Full English UI and Amharic (አማርኛ) UI, plus assistant replies in the user's language |

## Honest scope notes

These are deliberate, documented limits — not bugs:

* **No screenshots from accessibility.** Android 8's AccessibilityService cannot take
  screenshots. Visual capture would need a separate `MediaProjection` consent flow,
  which this build does **not** wire up; the assistant reads accessibility nodes only.
* **Protected content stays protected.** Banking apps, secure windows, password fields
  and system permission dialogs are refused or invisible. The assistant says so instead
  of guessing.
* **Android restricts some switches.** Wi-Fi toggling is blocked from Android 10, and
  Bluetooth toggling from Android 13. On those versions the app opens the right settings
  page and reports that it could not flip the switch itself.
* **Groq free status is not invented.** Groq publishes no per-model pricing. The FREE
  MODELS filter is only enabled for Groq when the server operator verifies models via a
  `GROQ_FREE_MODELS` secret; otherwise the UI explains why verification is impossible.
* **No API keys in the APK.** Only the public Supabase anon key ships. Provider keys are
  Edge Function secrets. If you prefer to use your own key, Settings → *Your own API keys*
  stores it in Android-Keystore-backed encrypted storage **on your device only** and the
  app then calls OpenRouter/Groq directly — nothing is uploaded, synced or bundled.

## Architecture

```
┌──────────────────────────── Android app (Kotlin, minSdk 26) ───────────────────────────┐
│  UI (Material 3, XML views)          AssistantController (shared state, last chat)      │
│   ├─ Auth (login / register / reset)  ├─ AgentEngine  ── streamed tokens, tool loop      │
│   ├─ Chat + conversation drawer       ├─ SystemPrompts ─ language, honesty, screen ctx   │
│   ├─ Model picker (FREE MODELS)       └─ ConfirmationGate (sensitive actions)            │
│   ├─ Settings + Setup wizard                                                             │
│   └─ FloatingAssistantService (overlay bubble + panel, foreground notification)          │
│                                                                                          │
│  PhoneActionManager (allowlist + JSON-schema validation + audit log)                     │
│   ├─ ScreenTools ──► ScreenAccessService (AccessibilityService)                          │
│   ├─ AppTools / SoundTools / ConnectivityTools / DisplayTools / TimeTools / CommsTools   │
│  Voice: SpeechInput (STT, language probe) · SpeechOutput (TTS)                            │
│  Storage: Room (conversations, messages, action log) · EncryptedSharedPreferences         │
└───────────────────────────────┬──────────────────────────────────────────────────────────┘
                                │ HTTPS + user JWT (anon key only)
┌───────────────────────────────▼──────────────────────────────────────────────────────────┐
│ Supabase                                                                                 │
│  Auth (GoTrue)  ·  Postgres + RLS (profiles, user_settings, conversations, messages,     │
│  action_logs)  ·  Edge Functions: ai-chat (SSE gateway), ai-models (catalog),            │
│  delete-account                                                                          │
│                                      │                                                   │
│                    OPENROUTER_API_KEY │ GROQ_API_KEY  (function secrets)                 │
└──────────────────────────────────────┼───────────────────────────────────────────────────┘
                                       ▼
                            OpenRouter API · Groq API
```

Flow of one command:

1. User speaks in the bubble over WhatsApp.
2. `SpeechInput` transcribes (Amharic or English, auto-detected from installed voices).
3. `AgentEngine` sends history + the allowlisted tool specs to `ai-chat`.
4. The model either answers, or names a tool from the allowlist.
5. Tool arguments are schema-validated; sensitive tools wait for the user's tap.
6. `PhoneActionManager` performs the Android call and reports a **verified** result.
7. The result goes back to the model, which explains what actually happened.

## Quick start (no computer required)

1. Push this repository to your GitHub account (or fork it).
2. Open **Actions → Android CI** on the latest commit. It builds and unit-tests the app.
3. Download the `my-ai-phone-apk` artifact, unzip, and install `app-debug.apk` on the
   phone (allow "install unknown apps" for your browser/file manager).
4. Open the app, create an account, and follow the setup wizard.

The app ships with the project's public Supabase URL and anon key (safe to publish;
RLS protects rows). To point it at **your own** Supabase project, see
[docs/BUILD.md](docs/BUILD.md) and [docs/BACKEND.md](docs/BACKEND.md).

**AI replies require backend keys.** Add `OPENROUTER_API_KEY` and/or `GROQ_API_KEY` as
Edge Function secrets — see [docs/BACKEND.md](docs/BACKEND.md). Without them the app
still authenticates, browses catalogs and shows a precise configuration error instead of
pretending to answer.

## Documentation

| Document | Contents |
| --- | --- |
| [docs/BUILD.md](docs/BUILD.md) | Build from a phone (GitHub Actions), build locally, release signing |
| [docs/BACKEND.md](docs/BACKEND.md) | Supabase project, SQL migration, Edge Functions, secrets, RLS verification |
| [docs/PERMISSIONS.md](docs/PERMISSIONS.md) | Every permission and Android setting, what it enables, and how to revoke |
| [docs/PRIVACY.md](docs/PRIVACY.md) | Data flow, retention, what is never collected |
| [docs/TESTING.md](docs/TESTING.md) | What was actually built/tested, and what still needs a physical device |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Module map, agent loop, extension points |

## Repository layout

```
app/                       Android application (Kotlin, XML views, ViewBinding)
  src/main/java/com/myaiphone/
    agent/                 AssistantController, AgentEngine, prompts, events
    ai/                    provider/model models, gateway client, SSE parsing
    data/                  Room, Supabase auth/REST client, repositories, sync
    phone/                 tool allowlist, validator, actions, ScreenController
    service/               ScreenAccessService, FloatingAssistantService
    voice/                 SpeechInput (STT), SpeechOutput (TTS)
    ui/                    auth, chat, conversations, models, settings, setup
  src/test/                JVM + Robolectric (API 26/27) unit tests
supabase/
  migrations/0001_init.sql schema + RLS policies + triggers
  functions/               ai-chat, ai-models, delete-account (Deno, zero imports)
.github/workflows/         Android CI (build, tests, APK artifacts)
docs/                      build, backend, permissions, privacy, testing, architecture
```

## Security properties

* Row Level Security on every table keyed to `auth.uid()`; message inserts additionally
  require ownership of the parent conversation.
* The Android client only holds the **anon** key; the service role key exists solely in
  Edge Functions.
* Tool execution is an allowlist, not a code channel: unknown tools and unexpected
  arguments are rejected before Android APIs are called.
* Sensitive tools (calls, brightness) run only after an explicit in-app confirmation.
* Secrets are never logged; the logger redacts token/key/password patterns.
* Screens are only read on demand, password fields are skipped, and the accessibility
  service is fully user-controlled from Android Settings.

## Version

`1.0.0` — see the build badge in Actions for the current CI status of this branch.

## Agent Mode (autonomous tasks)

The assistant can now run a whole objective on its own: it plans the work, executes one
verified step at a time, asks before anything that changes your data, and reports
exactly what happened.

| Capability | State |
| --- | --- |
| Planning, step execution, pause/resume/cancel, durable step storage | Implemented (`agent/AgentTaskRunner.kt`) |
| Three permission levels with a real approval card and audit rows | Implemented (`agent/plan/ApprovalPolicy.kt`) |
| GitHub + Gmail via Composio MCP (the only two integrations) | Implemented; needs `agent-mcp` deployed and your MCP URL |
| Prompt-injection fencing and secret redaction | Implemented (`agent/plan/PromptSafety.kt`) |
| Agent tables + owner-only RLS | Written (`supabase/migrations/0002_agent.sql`); **not applied yet** |
| MCP proxy Edge Function holding `COMPOSIO_API_KEY` | Written (`supabase/functions/agent-mcp`); **not deployed yet** |

Open **Agent Mode** from the toolbar to plan a task, watch the live activity feed,
approve level 2/3 actions, connect GitHub/Gmail and resume saved tasks. See
[docs/AGENT.md](docs/AGENT.md) for the operator guide, the honest status table, and
example objectives to try.
