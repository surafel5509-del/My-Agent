package com.myaiphone.data.repo

import com.myaiphone.core.Log
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.data.local.ConversationEntity
import com.myaiphone.data.local.MessageEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Bridges local preferences/history with the user's Supabase rows.
 *
 * On the first start of a signed-in session it restores the account's saved provider,
 * model and conversations; afterwards it pushes local changes. Everything is
 * best-effort: a failed sync never blocks the assistant.
 */
object AccountSync {

    private var syncedForUser: String? = null

    suspend fun syncIfNeeded() = withContext(Dispatchers.IO) {
        val session = ServiceLocator.auth.currentSession() ?: return@withContext
        if (syncedForUser == session.userId) return@withContext
        syncedForUser = session.userId
        try {
            restoreSettings()
            restoreConversations()
        } catch (t: Throwable) {
            Log.w("Account sync skipped", t)
        }
    }

    private suspend fun restoreSettings() {
        val remote = ServiceLocator.cloud.fetchSettings()
        if (remote == null) {
            pushLocalSettings()
            return
        }
        if (Prefs.modelId() == null) {
            val provider = remote.string("provider")
            val modelId = remote.string("model_id")
            if (provider != null && modelId != null) {
                Prefs.setProvider(provider)
                Prefs.setModel(modelId, remote.string("model_label"))
            }
            remote.string("theme")?.let { theme ->
                runCatching { Prefs.setThemeMode(com.myaiphone.core.ThemeMode.valueOf(theme.uppercase())) }
            }
            remote.string("app_language")?.let { lang ->
                runCatching { Prefs.setAppLanguage(com.myaiphone.core.AppLanguage.valueOf(lang.uppercase())) }
            }
            remote.boolean("auto_free_model")?.let { Prefs.setAutoFreeModel(it) }
            remote.boolean("tools_enabled")?.let { Prefs.setToolsEnabled(it) }
            remote.boolean("tts_enabled")?.let { Prefs.setTtsEnabled(it) }
            ServiceLocator.assistant.refreshSelection()
        } else {
            pushLocalSettings()
        }
    }

    private suspend fun restoreConversations() {
        val dao = ServiceLocator.database.conversations()
        if (dao.count() > 0) return
        val remote = ServiceLocator.cloud.fetchConversationSnapshot()
        if (remote.isEmpty()) return
        val messageDao = ServiceLocator.database.messages()
        remote.forEach { conv ->
            dao.upsert(
                ConversationEntity(
                    id = conv.id,
                    title = conv.title,
                    provider = conv.provider,
                    modelId = conv.modelId,
                    createdAt = conv.createdAt,
                    updatedAt = conv.updatedAt,
                    cloudSynced = true
                )
            )
            conv.messages.forEach { msg ->
                messageDao.upsert(
                    MessageEntity(
                        id = msg.id,
                        conversationId = conv.id,
                        role = msg.role,
                        content = msg.content,
                        createdAt = msg.createdAt,
                        actionSummary = msg.actionSummary,
                        failed = msg.failed,
                        cloudSynced = true
                    )
                )
            }
        }
        Log.i("Restored ${remote.size} conversations from the account")
    }

    suspend fun pushLocalSettings() {
        val payload = buildJsonObject {
            put("user_id", ServiceLocator.auth.currentSession()?.userId ?: return)
            put("provider", Prefs.provider())
            put("model_id", Prefs.modelId())
            put("model_label", Prefs.modelLabel())
            put("auto_free_model", Prefs.autoFreeModel())
            put("tools_enabled", Prefs.toolsEnabled())
            put("theme", Prefs.themeMode().name.lowercase())
            put("app_language", Prefs.appLanguage().name.lowercase())
            put("voice_language", Prefs.voiceLanguage().name.lowercase())
            put("tts_enabled", Prefs.ttsEnabled())
        }
        ServiceLocator.cloud.pushSettings(payload)
    }

    fun onSignedOut() {
        syncedForUser = null
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it.isString }?.content

    private fun JsonObject.boolean(key: String): Boolean? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull

    @Suppress("unused")
    private fun JsonObject.number(key: String): Int? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.jsonPrimitive?.content?.toIntOrNull()
}
