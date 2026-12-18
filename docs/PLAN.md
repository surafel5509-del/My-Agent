# Project plan and milestone status (M1–M9)

Status legend: **done** = implemented and verified by CI; **partial** = implemented,
not yet verified end to end; **open** = not started.

| # | Milestone | Status | What exists | What is missing |
| --- | --- | --- | --- | --- |
| M1 | Project structure and Android build | **done** | Gradle 8.7 / AGP 8.5.2 / Kotlin 1.9.25, minSdk 26, debug+release APKs, signature check, CI | — |
| M2 | Needle 3 runtime integration | **partial** | `com.cactus.CactusJNI` bound to the official symbols, `CactusRuntime`, `ModelStore`, `OnDeviceModel`; verified CI run downloads the official weights (SHA-256 matched) and builds an APK containing `needle3.cact` | the Android engine ships as a static library, so the NDK/JNI link is still missing; no inference on hardware |
| M3 | Tool calling and command execution | **partial** | `OfflineAssistant` executes allowlisted tools through `ToolRuntime` with schema validation and confirmations; argument coercion from model strings | verified against real Needle output on device |
| M4 | Simple conversational interface | **done** | `DialogueEngine` templates + state (EN/AM), no second model | richer topics, per-user style |
| M5 | Voice input/output | **done** (existing) | `SpeechInput`/`SpeechOutput` used by chat and floating bubble | on-device STT via Cactus `cactus_transcribe` (Whistle) is available upstream but not wired |
| M6 | Android integrations | **done** (existing) | app launcher, settings, screen reading, notifications, floating assistant, all permission-gated | — |
| M7 | Local memory and embeddings | **partial** | Room `local_memory`, cosine search, keyword fallback, embedding call through `cactus_embed` | embeddings run only when the model is present |
| M8 | Security, permissions, offline testing | **partial** | RLS-free local storage, permission-gated tools, no cloud in the offline path, checksum gate | airplane-mode test on hardware |
| M9 | Final APK and release documentation | **partial** | APK pipeline, docs, honest status tables | signing config, Play-style release notes, final on-device verification |

## Immediate next steps (in order)

1. Link the static Android engine with the NDK (see `docs/ONDEVICE.md` §4 "The exact
   remaining step"), so `lib/arm64-v8a/libcactus_engine.so` lands in the on-device APK.
2. Install that APK on an arm64 phone, open **On-device AI**, press *Load model*, and
   confirm `READY`, a real checksum line, and one real tool call ("open settings").
3. Record the engine's actual response JSON for a tool call and tighten
   `NeedleProtocol` if any key differs (the parser already tolerates the known spellings).
4. Wire `cactus_transcribe` (Whistle weights) for offline speech-to-text, replacing the
   platform `SpeechRecognizer` when the user asks for on-device-only dictation.
5. Only then mark M2/M3/M9 as done in this table.
