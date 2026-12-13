package com.myaiphone.app.data

import android.content.Context
import android.content.SharedPreferences
import com.myaiphone.app.ai.AiProvider
import com.myaiphone.app.ai.SelectedModel

/** Non-secret preferences. API credentials are never written to this preference file. */
class AppSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("my_ai_phone_preferences", Context.MODE_PRIVATE)

    var provider: AiProvider
        get() = AiProvider.fromId(prefs.getString(KEY_PROVIDER, null))
        set(value) { prefs.edit().putString(KEY_PROVIDER, value.id).apply() }

    fun selectedModel(provider: AiProvider = this.provider): SelectedModel? {
        val id = prefs.getString("model_${provider.id}_id", null)?.takeIf { it.isNotBlank() } ?: return null
        val name = prefs.getString("model_${provider.id}_name", id) ?: id
        return SelectedModel(id, name)
    }

    fun selectModel(provider: AiProvider, model: SelectedModel) {
        prefs.edit()
            .putString("model_${provider.id}_id", model.id)
            .putString("model_${provider.id}_name", model.name)
            .apply()
    }

    var language: String
        get() = prefs.getString(KEY_LANGUAGE, "en") ?: "en"
        set(value) { prefs.edit().putString(KEY_LANGUAGE, if (value == "am") "am" else "en").apply() }

    var theme: String
        get() = prefs.getString(KEY_THEME, "system") ?: "system"
        set(value) { prefs.edit().putString(KEY_THEME, value).apply() }

    var speakResponses: Boolean
        get() = prefs.getBoolean(KEY_SPEAK, false)
        set(value) { prefs.edit().putBoolean(KEY_SPEAK, value).apply() }

    var localDisplayName: String
        get() = prefs.getString(KEY_NAME, "") ?: ""
        set(value) { prefs.edit().putString(KEY_NAME, value.take(60)).apply() }

    var currentConversationId: Long
        get() = prefs.getLong(KEY_CONVERSATION, -1L)
        set(value) { prefs.edit().putLong(KEY_CONVERSATION, value).apply() }

    var overlayWasEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY, false)
        set(value) { prefs.edit().putBoolean(KEY_OVERLAY, value).apply() }

    fun setConnectionResult(provider: AiProvider, success: Boolean, detail: String = "") {
        prefs.edit().putBoolean("test_${provider.id}_success", success)
            .putLong("test_${provider.id}_at", System.currentTimeMillis())
            .putString("test_${provider.id}_detail", detail.take(120)).apply()
    }

    fun connectionStatus(provider: AiProvider): String? {
        val time = prefs.getLong("test_${provider.id}_at", 0L)
        if (time <= 0L) return null
        val label = if (prefs.getBoolean("test_${provider.id}_success", false)) "Last test succeeded" else "Last test failed"
        val detail = prefs.getString("test_${provider.id}_detail", "").orEmpty()
        return if (detail.isBlank()) label else "$label · $detail"
    }

    fun clearConnectionResult(provider: AiProvider) {
        prefs.edit().remove("test_${provider.id}_success").remove("test_${provider.id}_at").remove("test_${provider.id}_detail").apply()
    }

    fun clearAll() { prefs.edit().clear().apply() }

    private companion object {
        const val KEY_PROVIDER = "provider"
        const val KEY_LANGUAGE = "language"
        const val KEY_THEME = "theme"
        const val KEY_SPEAK = "speak_responses"
        const val KEY_NAME = "display_name"
        const val KEY_CONVERSATION = "current_conversation"
        const val KEY_OVERLAY = "overlay_was_enabled"
    }
}
