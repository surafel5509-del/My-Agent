# Testing status

This document is deliberately blunt about what has been executed and what has not.

## Last verified CI run

| Item | Value |
| --- | --- |
| Workflow run | `50329497490` (Android CI, 128 tests) and `50333537571` (on-device APK) — **success** |
| Commit | `1b7994f` (branch `arena/4bc5f5e5-my-agent`) |
| JVM tests | 92 tests across 16 classes, all passing |
| Artifacts | `my-ai-phone-apk` (9,059,055 B, debug + release), `build-log` |

## Automated, runs on every push (GitHub Actions)

| Check | Result |
| --- | --- |
| `gradle :app:testDebugUnitTest` | runs all JVM tests below |
| `gradle :app:assembleDebug` | produces installable debug APK |
| `gradle :app:assembleRelease` | R8/minified release APK |
| `aapt2 dump badging` | asserts package id, minSdk 26, targetSdk 34, permissions |
| `apksigner verify` | signature check on both APKs |
| Artifacts | `my-ai-phone-apk` (debug + release), `build-log`, test report |

### Unit tests

| Test class | What it proves |
| --- | --- |
| `FreeModelFilterTest` | free detection uses pricing only; missing metadata is "unknown", never free; Groq's unavailable verification yields no free models; preferred/tool/context selection order |
| `ToolValidatorTest` | required/unknown/typed/enum/range argument validation for tools |
| `AgentEngineTest` | tool-call loop, tool-result feedback, sensitive-action confirmation + denial, unknown tool rejection (`run_shell` is refused), invalid-argument rejection, gateway error surfacing, tools omitted when disabled |
| `ContextBudgetTest` | newest-first trimming, orphan `tool` results never lead a prompt, tool-call arguments count toward the budget, token estimate |
| `AgentResilienceTest` | retry of a transient failure before any text is shown, no retry after streaming started, duplicate tool call suppressed, landing prompt on the final step, step telemetry |
| `SseParserTest` | delta/done/[DONE]/comments/malformed-chunk handling, tool_calls in final event, catalog JSON contract |
| `KeyRulesTest` | sanitisation of pasted keys, minimum length, inner-space rejection, advisory prefix check, masking (keys are never shown in full) |
| `PrefsTest` (Robolectric **SDK 26**) | defaults, persistence of provider/model across restarts, `clearAll` preserves theme/language/onboarding, permission helpers on API 26 |
| `PrefsApi27Test` (Robolectric **SDK 27**) | settings layer on Android 8.1 |
| `ApprovalPolicyTest` | Composio tool names map to level 1/2/3; destructive/read-only annotations override heuristics; unknown tools fail safe at level 2 |
| `PromptSafetyTest` | external text is fenced, a closing tag inside content cannot escape the fence, truncation, injection markers, secret redaction |
| `RetryPolicyTest` | only transient failures retry, backoff grows and caps, attempts are bounded |
| `IdempotencyTest` | stable keys per task/step/tool/arguments, whitespace-insensitive, bounded length |
| `AgentPlannerTest` | JSON plan parsing (plain, fenced, nested), step cap, title filtering, deterministic fallback on prose or gateway failure |
| `McpSchemaTest` | MCP JSON-schema validation: required keys, null-as-missing, primitive/array types, enums, open vs closed objects |
| `CompositeToolRuntimeTest` | phone tools keep their path; level 1 runs without asking; level 2/3 block on approval and never execute on rejection; allowlist rejects unknown tools; schema errors reject before execution |
| `NeedleProtocolTest` | tools/messages JSON use the upstream OpenAI form; tool calls parse from object or string arguments; engine errors and garbage are reported as `Unparsable`, never as answers |
| `DialogueEngineTest` | local templates answer small talk, refuse to swallow commands, use the injected clock, and state the real model status |
| `MemoryIndexTest` | cosine similarity, semantic ranking, keyword fallback without vectors, byte round-trip |
| `ModelManifestTest` | the published `needle3.cact` name/SHA-256 match upstream `fetch.py`; a known FIPS digest is reproduced; snapshots never claim readiness |
| `OfflineAssistantTest` | tool calls execute only through the registry, sensitive tools block on approval, unknown tools are refused, missing model is stated, remember/recall round-trip, argument coercion |

Robolectric runs the real Android framework classes on the JVM at API 26/27, so these
tests exercise Android-8-specific code paths (permission helpers, Build checks) without a
device.

### Emulator smoke test (manual dispatch)

`.github/workflows/android.yml` also contains an `emulator` job that installs the APK on a
real API 26 system image, launches `LoginActivity` and fails on any `FATAL EXCEPTION`.
It runs only when dispatched by hand (`Run workflow` → *Run the API 26 emulator smoke test*)
because a full emulator boot is slow; it is not part of the per-push job.

State of that job as of this commit: the workflow downloads the `android-26;google_apis;x86`
image, creates the AVD and starts the emulator correctly, but the emulator had not finished
booting inside the hosted runner's budget in our trial runs, so **the APK launch has not
been confirmed by the emulator here**. Treat item 1 of the manual checklist below as the
authoritative check on your own phone.

## Manually verifiable in the published APK

These flows are implemented and compile/ship, but their behaviour depends on the phone,
the installed Google speech service and the AI provider account — so treat the checklist
as "to be run on your device":

| # | Flow | Where |
| --- | --- | --- |
| 1 | Install on Android 8, launch | APK from CI |
| 2 | Sign up, verify email, sign in, sign out | Login/Register/Settings |
| 3 | Load OpenRouter models (needs network; no key needed for the catalog) | Model picker |
| 4 | Load Groq models (needs `GROQ_API_KEY` secret) | Model picker |
| 5 | FREE MODELS button | Chat toolbar / Settings |
| 6 | Send a message and stream a reply (needs provider secret) | Chat |
| 7 | Provider/model saved after killing the app | Prefs/Room |
| 7b | Save your own OpenRouter/Groq key in Settings, chat, then restart and chat again | Settings → Your own API keys |
| 7c | Remove keys and confirm chat falls back to the server gateway | Settings → Remove keys |
| 8 | English voice input | Mic button |
| 9 | Amharic voice input | Mic + Settings → voice language |
| 10 | Floating bubble over another app | Settings → floating assistant |
| 11 | Voice command while another app is open | Bubble mic |
| 12 | Read screen text | "what's on my screen?" |
| 13 | Tap a UI element | "tap Send" |
| 14 | Verify an action result | action history |
| 15 | Confirm dialog for sensitive actions | "call …" |
| 16 | Dark/light/system theme | Settings |
| 17 | Missing permission handling | revoke mic/overlay |
| 18 | Network failure handling | airplane mode |
| 19 | Restart + background recovery | kill app, relaunch |
| 20 | Error paths (rate limit, bad key) | provider dashboard |

## Not implemented / not claimed

* No screenshots or visual screen understanding (no MediaProjection flow).
* No hidden/always-listening audio.
* No instrumented UI tests (Espresso) in this build.
* No iOS/web client.

## Reproducing a CI failure locally

```bash
gradle :app:testDebugUnitTest --info          # unit tests + stack traces
gradle :app:assembleDebug --stacktrace        # compile errors
```

The CI "Report diagnostics" step publishes compiler output as a check-run annotation, so
failures are readable from the Actions summary even without raw logs.

## Agent Mode: the sixteen requested cases

Status legend: **executed** = a CI/JVM run actually ran it; **manual** = needs a device
and/or your Composio account; **not run** = deliberately not claimed.

| # | Case | How | Status |
| --- | --- | --- | --- |
| 1 | Level 1 read tool runs without approval | `CompositeToolRuntimeTest` | executed |
| 2 | Level 2 modify tool asks first | `CompositeToolRuntimeTest`, `ApprovalPolicyTest` | executed |
| 3 | Level 3 irreversible tool requires explicit approval | `CompositeToolRuntimeTest` (send email) | executed |
| 4 | Rejected approval means the tool never runs | `CompositeToolRuntimeTest` | executed |
| 5 | Unknown tool name is rejected by the allowlist | `CompositeToolRuntimeTest` | executed |
| 6 | Invalid arguments are rejected before execution | `McpSchemaTest`, `CompositeToolRuntimeTest` | executed |
| 7 | Prompt injection cannot escape the data fence | `PromptSafetyTest` | executed |
| 8 | Secrets are redacted from logs/activity | `PromptSafetyTest` | executed |
| 9 | Retry only for transient failures, bounded attempts | `RetryPolicyTest` | executed |
| 10 | Idempotency key is stable across retries | `IdempotencyTest` | executed |
| 11 | Planner falls back instead of running without a plan | `AgentPlannerTest` | executed |
| 12 | Step cap and empty-title filtering | `AgentPlannerTest` | executed |
| 13 | Task status reflects partial vs complete | `AgentTaskRunner` report builder (covered by code review; no pure unit test yet) | not run |
| 14 | Pause/cancel persist and do not continue work | Device behaviour; needs an interactive run | manual |
| 15 | Resume after app restart continues from the first unfinished step | Device behaviour + Supabase rows | manual |
| 16 | Real GitHub/Gmail tool call through Composio | Requires your MCP URL and a deployed `agent-mcp` | manual |

Cases 14–16 are the ones that need a phone and your Composio account; they are not
claimed as passing.

## On-device (Needle 3) verification status

`docs/ONDEVICE.md` §4 is the authoritative table. Summary:

| Item | Status |
| --- | --- |
| On-device code compiles and its logic is unit-tested on every push | executed |
| `needle3.cact` checksum constant matches upstream | executed (`ModelManifestTest`) |
| Official `needle3.cact` downloaded and checksum-verified in CI | executed (runs `50332107499`, `50333537571`) |
| APK containing the model built and inspected (`unzip -l`, 35,335,380 B archive) | executed (`50333537571`) |
| Native engine inside that APK | **no** — upstream Android distribution is a static library (`engine=static`) |
| Real inference / tool call on an arm64 phone | **not run yet** (needs hardware) |

No inference result is claimed anywhere in this repository before those last two rows
exist.
