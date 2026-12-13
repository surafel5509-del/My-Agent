# MY AI PHONE

A standalone, native Kotlin Android assistant designed for Android 8.0/8.1 (API 26/27). It uses an app-private SQLite database and makes direct HTTPS requests from the device to Groq or OpenRouter. There is no Supabase, Firebase, custom backend, account service, or cloud chat sync.

## What is implemented

- **Native Android UI:** chat, saved conversation history/search/rename/delete/export, live model catalog, phone assistant, and settings screens; dark, light, and system themes; English and Amharic UI options.
- **Provider integration:** live `GET /models` requests and streaming `POST /chat/completions` requests for Groq and OpenRouter; user-selected provider/model persisted locally; API errors, authentication failures, rate limits, model availability, and network errors surfaced in the UI.
- **Free-model filtering:** OpenRouter models are called verified free only when the returned catalog explicitly supplies numeric zero for both prompt and completion pricing. `openrouter/free` is offered separately as a router, not misrepresented as a fixed model. No paid-model fallback is implemented. Groq's model list does not establish exact price or user entitlement, so the app does not claim Groq models are free.
- **Encrypted credentials:** entered Groq/OpenRouter keys are encrypted with AES-GCM and stored in private preferences; the AES key is held by Android Keystore. Saved keys are never displayed back, logged, or exported. Android backup is disabled.
- **Local storage:** SQLite stores conversations, messages, model metadata cache, action history, and an optional per-conversation memory table. User can rename, search, export (through the Android share sheet), clear model cache, or delete local data and keys.
- **Tool-constrained agent:** provider tool calls are parsed into a fixed allowlist. The app rejects unknown names, unknown arguments, invalid types, and out-of-range values. Sensitive actions request explicit per-action confirmation. No generated shell commands, arbitrary code, or scripts are executed.
- **Phone actions:** accessibility Back/Home/Recents, accessible click/scroll/type, installed-app launch, camera/gallery/calculator/settings intents, media volume and ringer mode, flashlight, brightness, alarm/timer, calendar, dialer, and SMS composer. SMS and dialer tools only open their composer; they never place a call or send a message.
- **Floating assistant:** draggable Android 8+ overlay bubble/panel, foreground service with a persistent notification and Stop action, local conversation reuse, voice input, and inline confirmation for sensitive phone actions.
- **Voice:** tap-to-start Android SpeechRecognizer input in `en-US` or `am-ET`, with text fallback and optional device text-to-speech.
- **Accessibility:** an explicitly user-enabled `AccessibilityService` keeps a short in-memory snapshot of the active application's accessible labels as accessibility events arrive. It attaches that snapshot to a provider request only when the user explicitly asks a screen-related question/action.

## Build and install

### Requirements

- Android Studio with **JDK 17** (Android Studio's embedded JDK is suitable).
- Android SDK Platform **35** and Build Tools installed through SDK Manager.
- Internet during the first Gradle sync/build so Gradle can obtain the Android/Kotlin plugins and dependencies.
- A physical Android 8.0/8.1 device or emulator for API 26/27 testing.

The project includes the Gradle 8.9 wrapper. From the repository root:

```bash
./gradlew :app:assembleDebug
```

On Windows:

```bat
gradlew.bat :app:assembleDebug
```

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

The debug variant is automatically signed with Gradle's local debug key and can be sideloaded. For a connected device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or copy the APK to the Android device and approve installation from that file source. A production release must be signed with a user-owned release key; no signing credentials are included in this project.

### First run

1. Open MY AI PHONE. No account or network is needed to use local settings/history.
2. In **Settings**, paste and save a Groq or OpenRouter API key. The key is stored encrypted on-device. Use **Test connection** to check provider access.
3. In **Models**, refresh the selected provider's current catalog and select a model. The prominent **FREE MODELS** action fetches OpenRouter metadata and filters strictly on zero input and output prices; it also lists the OpenRouter free router separately.
4. Chat. Message text and the small relevant recent history window are sent directly to the chosen provider for inference.
5. To use the overlay, open **Phone**, grant Android's “Display over other apps” permission, then start the floating assistant. The foreground notification remains visible and has a Stop control.
6. Accessibility and microphone/camera permissions are separate and optional. Enable Accessibility manually in Android Settings only if you want accessible screen reading/actions. Tap the microphone for each speech-recognition session; audio is not recorded in the background.

## GitHub Actions build and tests

The `.github/workflows/android-ci.yml` workflow builds the debug APK, runs the pricing unit tests, and runs offline app smoke tests on Android API 26 and API 35 emulators. A successful run uploads the installable `my-ai-phone-debug-apk` artifact (debug-signed by Gradle) plus test reports. Download it from the successful GitHub Actions run's **Artifacts** section. No provider key or network access is needed by the emulator smoke tests.

## Android version and permission notes

- `minSdk = 26`, `targetSdk = 28`, `compileSdk = 35`. Runtime code uses Android public APIs available on API 26 or checks newer API levels. Target 28 is used intentionally for legacy personal-use compatibility; it is not a current Play Store targeting configuration.
- On Android 8, direct Wi-Fi and Bluetooth toggles are attempted only through public APIs and can still be rejected by the OS or device vendor. On Android 10+ the app opens the appropriate Settings page instead of claiming a direct toggle worked.
- Flashlight control needs the optional camera permission. Brightness writes require the separate Android “modify system settings” approval. Missing permissions are not bypassed.
- Floating overlays require the user to grant overlay permission. A user must manually enable Accessibility in system settings. Secure windows, protected apps, custom views, and apps that do not expose accessible labels cannot be read or controlled. Actions are limited to accessible nodes Android exposes.
- Speech recognition availability and Amharic language support depend on the device's installed recognition provider. Recognition may use that configured provider's network service. The microphone starts only after an explicit user tap; text input remains available.
- The overlay is a foreground service only while the user starts it; Android/OEM battery policies can still stop it. It is not an always-listening wake-word service.
- Visual screen capture/MediaProjection is not implemented. The app does not capture screenshots or bypass protected content.

## Privacy and security

This is a personal-use, direct-to-provider design. A key stored on a phone is less protected than a key kept behind a secured backend; a rooted, compromised, or unlocked device can expose it. Android Keystore protects the local AES key, but does not turn a user-owned device into a secure multi-user API gateway.

Chat history and action history are stored in app-private SQLite. This project does not individually encrypt the database; it relies on Android app sandboxing and device storage encryption. App backup is disabled. No analytics, remote account, database sync, or hidden upload is implemented. Export is user-initiated and includes chat text only, never API keys.

When a message is sent, the message plus a bounded recent context for that same conversation goes to the selected AI provider. The active application's accessible text is added only for a request that explicitly refers to the current screen. The app does not attach the full database, other conversations, microphone recordings, or other apps' screens. The selected provider processes the submitted data under its own terms and retention policy.

## Environment/build status

The sandbox used for local editing does not have a JDK or Android SDK, so Gradle could not be run locally. GitHub Actions successfully built the debug APK and passed the pricing unit test plus Android emulator smoke tests on API 26 and API 35. Download the `my-ai-phone-debug-apk` artifact from the successful **Android CI** run in the repository's Actions tab; it is debug-signed for sideloading, not release-signed. The smoke tests cover app launch/navigation, local database persistence, Keystore-backed secret storage, and allowlist validation. They do not exercise live Groq/OpenRouter requests (no test credentials are used), every phone action, API 27, or a physical/OEM Android device.
