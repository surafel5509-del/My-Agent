# Privacy

## What is stored, and where

| Data | Location | Who can read it |
| --- | --- | --- |
| Email, password hash | Supabase Auth | you (password is hashed by GoTrue) |
| Display name | `profiles` | you only (RLS) |
| Provider, model, theme, language, voice preferences | device `SharedPreferences` + `user_settings` | you only |
| Conversations and messages | Room DB on device + `conversations` / `messages` | you only |
| Phone-action audit log | Room DB + `action_logs` | you only |
| Session tokens | `EncryptedSharedPreferences` (Android Keystore), with a private-preferences fallback on devices with broken keystores | app sandbox |
| Screen content | **never persisted** — read on demand, held in memory for the current request | sent only to the AI provider you selected, only when a tool like `get_screen_context` is used |
| Your own provider key (optional, Settings → API keys) | `EncryptedSharedPreferences` on this device only | nobody else — never uploaded, never synced, never in the APK |
| Audio | **never persisted** — handled by the system speech service you already installed | Google's recogniser, under your device settings |

## Data flow

1. **Authentication** — email/password goes to Supabase Auth over HTTPS.
2. **Chat** — if you saved your own provider key, the request goes **straight from your
   phone to OpenRouter/Groq** with that key and never touches Supabase. Otherwise the app
   sends your message, recent conversation turns, selected tool
   definitions and (optionally) a screen snapshot to the `ai-chat` Edge Function with your
   JWT. The function forwards it to OpenRouter or Groq using a server-side key.
3. **Models** — the catalog is fetched by `ai-models`; pricing metadata comes from the
   provider.
4. **Phone actions** — executed on-device by `PhoneActionManager`. Only the tool name,
   arguments and result summary are stored (locally and, best-effort, in `action_logs`).
5. **Voice** — `SpeechRecognizer` uses the installed speech service (usually Google).
   Amharic support depends on that service; the app tells you when it is unavailable.
   Text-to-speech uses the installed TTS engine.

## What is never collected

* No analytics, crash reporting or advertising SDKs.
* No background screen capture, no screenshots, no keylogging.
* No passwords, OTPs, banking details or secure-window content — password fields are
  skipped in the accessibility snapshot and refused by `enter_text`.
* No API keys or tokens in logs (the logger redacts them).

## Retention and deletion

* Local data stays until you clear it (Settings → Privacy → Clear all conversations) or
  uninstall the app.
* Cloud data stays until you delete conversations, clear history, or delete the account.
* **Delete account** calls the `delete-account` Edge Function which removes the auth user;
  cascading foreign keys delete profile, settings, conversations, messages and actions.
* To rotate a leaked provider key, update the Edge Function secret — no user data needs
  to change.

## Third parties

| Party | Receives | When |
| --- | --- | --- |
| Supabase | account data, chats, action log | always |
| OpenRouter / Groq | the prompt, recent turns, tool definitions, screen snapshot (and your key, as the `Authorization` header, when you use your own) | when you send a message |
| Google (speech) | audio while listening; transcript | when you tap the microphone |

## Honest limitations

* Accessibility snapshots are limited to what apps expose. Secure windows (banking,
  password managers, some DRM content) return nothing and the assistant says so.
* Amharic speech recognition is not guaranteed; typed input always works.
* Free-model availability and rate limits are controlled by the providers and can change
  at any time.
