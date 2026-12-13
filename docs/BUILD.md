# Building MY AI PHONE

Three ways to get an installable APK, in order of how little setup they need.

---

## 1. From an Android phone only (no computer)

Everything is automated in GitHub Actions, so a phone with a browser is enough.

1. **Put the code on GitHub.** If you received this as a repository, push it:
   ```bash
   git push origin arena/4bc5f5e5-my-agent
   ```
   (Or fork it on github.com and upload the files with GitHub's web editor.)

2. **Let CI build it.** Open the repository → **Actions** → **Android CI**.
   Every push runs:
   * `gradle :app:testDebugUnitTest` (JVM + Robolectric API 26/27 tests)
   * `gradle :app:assembleDebug :app:assembleRelease`
   * APK inspection (`aapt2 dump badging`, `apksigner verify`)

3. **Download the APK.** On the finished run, scroll to **Artifacts** →
   `my-ai-phone-apk` → unzip on the phone. You get:
   * `app-debug.apk` — install this one for personal use (debug-signed, `minSdk 26`)
   * `app-release.apk` — minified build, signed with the same debug key so it still installs

4. **Install.** Tap the APK in your file manager. Allow **Install unknown apps** for that
   app when Android asks. If Play Protect warns about an unknown developer, choose
   **Install anyway** (it is your own build).

5. **First run.** Create an account, verify the email, then follow the setup wizard.
   To make AI replies work you must add provider keys to your Supabase project — see
   [BACKEND.md](BACKEND.md).

### Rebuilding after edits

Any push to any branch rebuilds automatically. To build a specific commit:
Actions → Android CI → **Run workflow** → pick the branch.

### Optional: Android 8 emulator smoke test

`.github/workflows/emulator.yml` boots an **API 26** emulator, installs the APK, launches
it, and fails the run if the app crashes. Trigger it manually:
Actions → **Android 8 emulator smoke test** → Run workflow.

---

## 2. Local build on a computer

Requirements:

* JDK 17
* Android SDK with **platform 34** and **build-tools 34.0.0**
* Gradle 8.7 (or use the wrapper properties in `gradle/wrapper/`)

```bash
git clone <your repo> my-ai-phone
cd my-ai-phone
cp local.properties.template local.properties   # set sdk.dir=/path/to/Android/sdk
gradle :app:assembleDebug                      # -> app/build/outputs/apk/debug/
gradle :app:testDebugUnitTest                  # JVM + Robolectric tests
```

Install on a connected phone:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -s MyAiPhone
```

### Pointing the app at another backend

The public defaults live in `gradle.properties`:

```properties
MYAI_SUPABASE_URL=https://<ref>.supabase.co
MYAI_SUPABASE_ANON_KEY=<anon or publishable key>
```

Override without touching tracked files:

```bash
gradle :app:assembleDebug \
  -PMYAI_SUPABASE_URL=https://newref.supabase.co \
  -PMYAI_SUPABASE_ANON_KEY=eyJ...
```

or put the two keys in `local.properties` (git-ignored).

> Only the **anon/publishable** key belongs in the app. Never put the
> `service_role`/secret key or provider API keys here.

### Release build with your own keystore

`app/build.gradle.kts` signs release builds with the debug key so artifacts install
anywhere. For a store build:

```bash
keytool -genkeypair -v -keystore release.jks -alias myai -keyalg RSA -keysize 2048 -validity 10000
```

Add to `~/.gradle/gradle.properties`:

```properties
MYAI_STORE_FILE=/absolute/path/release.jks
MYAI_STORE_PASSWORD=...
MYAI_KEY_ALIAS=myai
MYAI_KEY_PASSWORD=...
```

then swap the signing config in `app/build.gradle.kts`:

```kotlin
signingConfigs {
    create("release") {
        storeFile = file(project.findProperty("MYAI_STORE_FILE") as String)
        storePassword = project.findProperty("MYAI_STORE_PASSWORD") as String
        keyAlias = project.findProperty("MYAI_KEY_ALIAS") as String
        keyPassword = project.findProperty("MYAI_KEY_PASSWORD") as String
    }
}
buildTypes { getByName("release") { signingConfig = signingConfigs.getByName("release") } }
```

---

## 3. Versioning

* `versionName` / `versionCode`: `app/build.gradle.kts` (`defaultConfig`).
* The version shown in Settings → About comes from `BuildConfig.APP_VERSION_LABEL`.
* `minSdk = 26`, `targetSdk = 34`, `compileSdk = 34` — do not raise `minSdk`.

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| CI fails at configure step | Check the annotation on the failed run (Actions → run → red step); it includes compiler output |
| `SDK location not found` | Create `local.properties` with `sdk.dir=...` |
| APK installs but no floating bubble | Grant **Display over other apps**, then toggle the assistant on in Settings |
| "Backend not configured" | `MYAI_SUPABASE_URL` / anon key missing, or Supabase project paused |
| Chat returns a configuration error | Provider secret missing in Supabase (see BACKEND.md) |
