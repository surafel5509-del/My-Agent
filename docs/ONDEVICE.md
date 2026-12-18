# On-device AI (Needle 3 + Cactus engine)

This document is the compatibility report and integration contract for running the
official Needle 3 model on the phone. Every statement below is tied to upstream code or
to a CI step in this repository; nothing here is inferred from marketing copy.

## 1. Verified upstream facts

| Fact | Evidence |
| --- | --- |
| Needle 3 is a 29–121M parameter model for tool calling, device control and structured extraction (not a chat LLM) | `cactus-compute/cactus` → `llms.txt` §3, line 3 |
| Weights file is `needle3.cact` (~35 MB, 2-bit) | `cactus/agent/fetch.py` → `BASE_WEIGHTS = {3: "needle3.cact"}` |
| Published SHA-256 for `needle3.cact` | `cactus/agent/fetch.py` → `MODEL_SHA256[3] = c9d915eca282ed42d1a09b143b592adb4cc6744ffe2d294adf5cfc5548170c38` |
| Official Android engine build exists (arm64-v8a, API 21+) | `cactus-compute/engine` → `android/README.md`, `android/CMakeLists.txt`, `android/build.sh` |
| Prebuilt Android engine is distributed | `cactus/agent/fetch.py` → `PLATFORMS` includes `android-arm64`, `android-armv7`, `android-riscv64` |
| Engine C API | `engine/cactus-engine/cactus_engine.h` → `cactus_init`, `cactus_complete`, `cactus_embed`, `cactus_transcribe`, `cactus_destroy` |
| JNI class and exact signatures | `engine/android/cactus_jni.cpp` → `Java_com_cactus_CactusJNI_nativeInit/nativeComplete/nativeEmbed/...` |
| Buffer conventions | `engine/bindings/kotlin/Cactus.android.kt` → 1 MiB text buffer, `FloatArray(4096)` embeddings, `rc < 0` → `nativeGetLastError()` |
| Tool JSON form | `cactus/llms.txt` (OpenAI function form), `bindings/kotlin/Cactus.kt` → `CactusTool(type="function", function=...)` |
| Model download is one-time; inference is local | `cactus/llms.txt` §3 and `cactus/agent/runtime.py` (no network on `cactus_complete`) |

Compatibility with this app:

| Requirement | App | Verdict |
| --- | --- | --- |
| Engine minimum API 21 | minSdk 26 | compatible |
| Engine ABI | `arm64-v8a` (also armv7/riscv64) | arm64 phones work; **x86 emulators cannot run inference** |
| Weights on disk | `<filesDir>/models/needle3.cact` | same layout `CactusModelManager` uses on Android |
| Kotlin bindings from Maven | `com.cactuscompute:cactus:1.4.1-beta` is built with **Kotlin 2.2.0** | not used here: this module is Kotlin 1.9.25, so the JNI surface is bound directly (no version coupling) |

## 2. How this repository integrates it

```
ui/ondevice/OnDeviceActivity (Compose)
        │
        ▼
local/OfflineAssistant ── dialogue templates (no model) ── local/MemoryIndex (cosine)
        │                                   │
        │                                   └── Room `local_memory` (vectors optional)
        ▼
local/OnDeviceModel ── local/NeedleProtocol (messages/tools/options JSON, response parsing)
        │
        ▼
local/CactusRuntime ── com.cactus.CactusJNI (declarations copied from upstream)
        │
        ▼
libcactus_engine.so (arm64-v8a)  +  needle3.cact
```

Design rules that are enforced in code:

* **No secret, no cloud.** The offline path has no network call at all; `McpClient` and
  the Supabase gateway are only used by the separate online agent.
* **No invented API.** `com/cactus/CactusJNI.kt` declares exactly the symbols that exist
  in `android/cactus_jni.cpp`, with the same names and parameter order, and only the
  subset used here.
* **No fake success.** Missing archive → `NOT_INSTALLED`; wrong SHA-256 → `CORRUPT`;
  `.so` absent for the ABI → `RUNTIME_UNAVAILABLE`; engine `rc < 0` → the engine's own
  error string. The UI prints these, and the assistant refuses to guess.
* **Response parsing is defensive.** The header does not document the response object's
  field names, so `NeedleProtocol.parse` accepts the spellings used by upstream clients
  (`function_calls`/`tool_calls`, `text`/`response`/`content`/`message`, `confidence`)
  and returns `Unparsable(raw, reason)` otherwise — the raw payload is shown to the
  user instead of a plausible-looking answer.

## 3. Building an APK that actually contains the model

The normal push build does **not** bundle weights or the native engine (it must stay
fast and model-free). The `.gitignore` excludes `needle3.cact` and `jniLibs/*.so`.
To produce the on-device APK, run the manual workflow:

```bash
gh workflow run "On-device APK (Needle 3 + Cactus engine)"
```

It performs exactly the official download process and fails loudly if anything is off:

```bash
pip install "cactus-compute>=4"
cactus download needle3 --out app/src/main/assets/models
cactus download android-arm64 --out /tmp/cactus-android
cp /tmp/cactus-android/**/libcactus_engine.so app/src/main/jniLibs/arm64-v8a/
sha256sum app/src/main/assets/models/needle3.cact   # must equal c9d915…0c38
gradle :app:assembleDebug
unzip -l app-debug.apk | grep -E "needle3.cact|libcactus_engine.so"
```

Locally (Android Studio or Termux with the NDK) the same commands work; alternatively
drop the archive into the app's private storage for a sideloaded install:

```bash
adb push needle3.cact /data/local/tmp/
adb shell run-as com.myaiphone.debug mkdir -p files/models
adb shell run-as com.myaiphone.debug cp /data/local/tmp/needle3.cact files/models/
```

## 4. What is verified, and what is not

Verification runs (real CI evidence, not claims):

| Run | What it proved |
| --- | --- |
| `50329497490` (Android CI) | 128 JVM tests + debug/release APKs pass with the on-device layer compiled in |
| `50332107499` (on-device APK) | official `needle3.cact` downloaded from `Cactus-Compute/needle3`@`d6c7d6a2…`, **checksum `c9d915…0c38` matched**, engine manifest checksum matched, APK built with the model inside |
| `50333537571` (on-device APK) | same, plus published annotations: `assets/models/needle3.cact` = 35,335,380 bytes inside `app-debug.apk`, `engine=static` |

| Claim | Status |
| --- | --- |
| Normal CI build + all JVM tests pass with the on-device code compiled in | **verified** |
| JSON protocol, response parsing, dialogue templates, cosine/keyword memory, permission gating, argument coercion | **verified** by JVM tests |
| `needle3.cact` name + SHA-256 match upstream `fetch.py` | **verified** in CI against the real download |
| An APK containing the official model exists as a CI artifact (`my-ai-phone-ondevice-apk`, ~54 MB) | **verified** |
| The native engine is inside that APK | **no** — upstream publishes Android as a **static library** (`libcactus_engine.a`), and the step logged `engine=static`. The JNI wrapper still has to be compiled with the NDK |
| Real inference / tool call on an arm64 phone | **not run** — needs the NDK-linked build first |

### The exact remaining step for M2

Upstream Android distribution = static library + header (`engine/android/README.md`,
`cactus download android-arm64`). Linking it is a bounded, mechanical task:

1. copy `engine/android/cactus_jni.cpp` (same pinned revision) and `cactus_engine.h`
   into `app/src/main/cpp/`;
2. place the downloaded `libcactus_engine.a`, `libcactus_engine.h` and the mbedtls
   archives (`arm64-v8a/lib/libmbed{crypto,tls,x509}.a`) beside it;
3. add a `CMakeLists.txt` that builds `cactus_jni.cpp` and links
   `cactus_engine`, `curl`, `mbedtls`, `mbedcrypto`, `mbedx509`, `android`, `log`, `z`,
   with `abiFilters "arm64-v8a"` and `externalNativeBuild.cmake`;
4. rebuild the on-device APK — `libcactus_engine.so` then appears under
   `lib/arm64-v8a/`, and the loader (`CactusRuntime.ensureLibrary`) picks it up.

Until that lands, the app's own status text is accurate: the model is verified on disk,
the runtime is unavailable, and the assistant answers from templates and memory only.
