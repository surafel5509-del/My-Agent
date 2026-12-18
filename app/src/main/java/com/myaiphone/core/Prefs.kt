package com.myaiphone.core

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class AppLanguage(val tag: String) { SYSTEM(""), ENGLISH("en"), AMHARIC("am") }

enum class VoiceLanguage(val tag: String) { AUTO("auto"), ENGLISH("en-US"), AMHARIC("am-ET") }

/**
 * Small, synchronous preference store. The assistant needs settings immediately
 * (also from a Service / overlay), so SharedPreferences is the right fit here.
 */
object Prefs {

    private const val FILE = "myai_prefs"
    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        // getSharedPreferences is cached by the framework, so re-resolving is cheap and
        // keeps tests (and process restarts) from holding a stale instance.
        sp = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    // ---- Theme ----
    fun themeMode(): ThemeMode =
        runCatching { ThemeMode.valueOf(sp.getString(KEY_THEME, ThemeMode.SYSTEM.name)!!) }
            .getOrDefault(ThemeMode.SYSTEM)

    fun setThemeMode(mode: ThemeMode) {
        sp.edit().putString(KEY_THEME, mode.name).apply()
        applyTheme(mode)
    }

    fun applyTheme(mode: ThemeMode = themeMode()) {
        val night = when (mode) {
            ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
        }
        if (AppCompatDelegate.getDefaultNightMode() != night) {
            AppCompatDelegate.setDefaultNightMode(night)
        }
    }

    // ---- App language ----
    fun appLanguage(): AppLanguage =
        runCatching { AppLanguage.valueOf(sp.getString(KEY_LANG, AppLanguage.SYSTEM.name)!!) }
            .getOrDefault(AppLanguage.SYSTEM)

    fun setAppLanguage(lang: AppLanguage) {
        sp.edit().putString(KEY_LANG, lang.name).apply()
        val locales = if (lang.tag.isEmpty()) LocaleListCompat.getEmptyLocaleList()
        else LocaleListCompat.forLanguageTags(lang.tag)
        AppCompatDelegate.setApplicationLocales(locales)
    }

    fun applyAppLanguage() {
        val lang = appLanguage()
        val desired = if (lang.tag.isEmpty()) LocaleListCompat.getEmptyLocaleList()
        else LocaleListCompat.forLanguageTags(lang.tag)
        if (AppCompatDelegate.getApplicationLocales() != desired) {
            AppCompatDelegate.setApplicationLocales(desired)
        }
    }

    // ---- Voice ----
    fun voiceLanguage(): VoiceLanguage =
        runCatching { VoiceLanguage.valueOf(sp.getString(KEY_VOICE_LANG, VoiceLanguage.AUTO.name)!!) }
            .getOrDefault(VoiceLanguage.AUTO)

    fun setVoiceLanguage(v: VoiceLanguage) = sp.edit().putString(KEY_VOICE_LANG, v.name).apply()

    fun ttsEnabled(): Boolean = sp.getBoolean(KEY_TTS, false)
    fun setTtsEnabled(v: Boolean) = sp.edit().putBoolean(KEY_TTS, v).apply()

    fun voicePreview(): Boolean = sp.getBoolean(KEY_VOICE_PREVIEW, true)
    fun setVoicePreview(v: Boolean) = sp.edit().putBoolean(KEY_VOICE_PREVIEW, v).apply()

    // ---- Agent ----
    fun toolsEnabled(): Boolean = sp.getBoolean(KEY_TOOLS, true)
    fun setToolsEnabled(v: Boolean) = sp.edit().putBoolean(KEY_TOOLS, v).apply()

    fun autoFreeModel(): Boolean = sp.getBoolean(KEY_AUTO_FREE, false)
    fun setAutoFreeModel(v: Boolean) = sp.edit().putBoolean(KEY_AUTO_FREE, v).apply()

    // ---- Provider / model selection (persisted across restarts & logins) ----
    fun provider(): String = sp.getString(KEY_PROVIDER, PROVIDER_OPENROUTER) ?: PROVIDER_OPENROUTER
    fun setProvider(id: String) = sp.edit().putString(KEY_PROVIDER, id).apply()

    fun modelId(): String? = sp.getString(KEY_MODEL, null)
    fun modelLabel(): String? = sp.getString(KEY_MODEL_LABEL, null)
    fun setModel(id: String?, label: String?) {
        sp.edit().putString(KEY_MODEL, id).putString(KEY_MODEL_LABEL, label).apply()
    }

    fun freeModelId(provider: String): String? = sp.getString(KEY_FREE_MODEL + provider, null)
    fun setFreeModelId(provider: String, modelId: String?) =
        sp.edit().putString(KEY_FREE_MODEL + provider, modelId).apply()

    // ---- Floating assistant ----
    fun floatingDesired(): Boolean = sp.getBoolean(KEY_FLOATING, false)
    fun setFloatingDesired(v: Boolean) = sp.edit().putBoolean(KEY_FLOATING, v).apply()

    fun bubbleX(): Int = sp.getInt(KEY_BUBBLE_X, -1)
    fun bubbleY(): Int = sp.getInt(KEY_BUBBLE_Y, -1)
    fun saveBubblePosition(x: Int, y: Int) =
        sp.edit().putInt(KEY_BUBBLE_X, x).putInt(KEY_BUBBLE_Y, y).apply()

    // ---- Chat ----
    fun lastConversationId(): String? = sp.getString(KEY_LAST_CONV, null)
    fun setLastConversationId(id: String?) = sp.edit().putString(KEY_LAST_CONV, id).apply()

    fun lastEmail(): String? = sp.getString(KEY_LAST_EMAIL, null)
    fun setLastEmail(email: String?) = sp.edit().putString(KEY_LAST_EMAIL, email).apply()

    fun onboardingDone(): Boolean = sp.getBoolean(KEY_ONBOARDING, false)
    fun setOnboardingDone(v: Boolean) = sp.edit().putBoolean(KEY_ONBOARDING, v).apply()

    fun hasSeenAccessibilityDisclosure(): Boolean = sp.getBoolean(KEY_A11Y_DISCLOSURE, false)
    fun setHasSeenAccessibilityDisclosure(v: Boolean) =
        sp.edit().putBoolean(KEY_A11Y_DISCLOSURE, v).apply()

    fun clearAll() {
        @Suppress("UNUSED_EXPRESSION")
        check(::sp.isInitialized) { "Prefs.init() was not called" }
        val theme = themeMode()
        val lang = appLanguage()
        val onboarded = onboardingDone()
        sp.edit().clear()
            .putString(KEY_THEME, theme.name)
            .putString(KEY_LANG, lang.name)
            .putBoolean(KEY_ONBOARDING, onboarded)
            .apply()
    }

    const val PROVIDER_OPENROUTER = "openrouter"
    const val PROVIDER_GROQ = "groq"

    private const val KEY_THEME = "theme_mode"
    private const val KEY_LANG = "app_language"
    private const val KEY_VOICE_LANG = "voice_language"
    private const val KEY_TTS = "tts_enabled"
    private const val KEY_VOICE_PREVIEW = "voice_preview"
    private const val KEY_TOOLS = "tools_enabled"
    private const val KEY_AUTO_FREE = "auto_free_model"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_MODEL = "model_id"
    private const val KEY_MODEL_LABEL = "model_label"
    private const val KEY_FREE_MODEL = "free_model_"
    private const val KEY_FLOATING = "floating_desired"
    private const val KEY_BUBBLE_X = "bubble_x"
    private const val KEY_BUBBLE_Y = "bubble_y"
    private const val KEY_LAST_CONV = "last_conversation"
    private const val KEY_LAST_EMAIL = "last_email"
    private const val KEY_ONBOARDING = "onboarding_done"
    private const val KEY_A11Y_DISCLOSURE = "a11y_disclosure_seen"
}
