package com.myaiphone.data.repo

import com.myaiphone.core.Log
import com.myaiphone.data.local.ActionLogEntity
import com.myaiphone.data.local.ConversationEntity
import com.myaiphone.data.local.MessageEntity
import com.myaiphone.data.remote.Http
import com.myaiphone.data.remote.SupabaseAuth
import com.myaiphone.data.remote.SupabaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Best-effort mirror of conversations, messages and action history in Supabase.
 * Every table is protected by Row Level Security keyed on auth.uid(), so a user can
 * only ever read or write their own rows.
 */
class CloudRepository(
    private val config: SupabaseConfig,
    private val auth: SupabaseAuth
) {

    suspend fun pushConversation(conversation: ConversationEntity) {
        upsert("conversations", conversation.toJson())
    }

    suspend fun pushMessage(message: MessageEntity) {
        upsert("messages", message.toJson())
    }

    suspend fun pushActionLog(log: ActionLogEntity) {
        upsert("action_logs", log.toJson())
    }

    suspend fun deleteConversation(id: String) {
        request("DELETE", "conversations?id=eq.${enc(id)}")
    }

    suspend fun deleteAllConversations() {
        val userId = auth.currentSession()?.userId ?: return
        request("DELETE", "conversations?user_id=eq.${enc(userId)}")
    }

    suspend fun syncConversation(conversation: ConversationEntity, messages: List<MessageEntity>) {
        pushConversation(conversation)
        messages.forEach { pushMessage(it) }
    }

    private suspend fun upsert(table: String, body: JsonObject) = withContext(Dispatchers.IO) {
        request("POST", "$table?on_conflict=id", body.toString())
    }

    private suspend fun request(method: String, path: String, body: String? = null) {
        withContext(Dispatchers.IO) {
            val token = auth.validAccessToken() ?: return@withContext
            val builder = Request.Builder()
                .url("${config.restBase}/$path")
                .addHeader("apikey", config.anonKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "resolution=merge-duplicates,return=minimal")
            when (method) {
                "POST" -> builder.post((body ?: "{}").toRequestBody(Http.JSON_MEDIA))
                "DELETE" -> builder.delete()
                else -> builder.get()
            }
            runCatching {
                Http.client.newCall(builder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w("Cloud sync $method $path failed: ${resp.code}")
                    }
                }
            }.onFailure { Log.w("Cloud sync $method $path error", it) }
        }
    }

    private suspend fun pull(path: String): String? = withContext(Dispatchers.IO) {
        val token = auth.validAccessToken() ?: return@withContext null
        val request = Request.Builder()
            .url("${config.restBase}/$path")
            .addHeader("apikey", config.anonKey)
            .addHeader("Authorization", "Bearer $token")
            .build()
        runCatching {
            Http.client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    suspend fun fetchCloudConversations(): List<JsonObject> {
        val body = pull("conversations?select=id,title,provider,model_id,created_at,updated_at&order=updated_at.desc&limit=100")
            ?: return emptyList()
        return runCatching {
            Json.decodeFromString<List<JsonObject>>(body)
        }.getOrDefault(emptyList())
    }

    // ---- user settings ----

    suspend fun pushSettings(settings: JsonObject) {
        val token = auth.validAccessToken() ?: return
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${config.restBase}/user_settings?on_conflict=user_id")
                .post(settings.toString().toRequestBody(Http.JSON_MEDIA))
                .addHeader("apikey", config.anonKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Prefer", "resolution=merge-duplicates,return=minimal")
                .build()
            runCatching {
                Http.client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) Log.w("Settings sync failed: ${resp.code}")
                }
            }.onFailure { Log.w("Settings sync error", it) }
        }
    }

    suspend fun fetchSettings(): JsonObject? {
        val body = pull("user_settings?select=provider,model_id,model_label,auto_free_model,tools_enabled,theme,app_language,voice_language,tts_enabled&limit=1")
            ?: return null
        return runCatching {
            Json.decodeFromString<List<JsonObject>>(body).firstOrNull()
        }.getOrNull()
    }

    // ---- conversation restore ----

    data class CloudConversation(
        val id: String,
        val title: String,
        val provider: String,
        val modelId: String,
        val createdAt: Long,
        val updatedAt: Long,
        val messages: List<CloudMessage>
    )

    data class CloudMessage(
        val id: String,
        val role: String,
        val content: String,
        val actionSummary: String?,
        val failed: Boolean,
        val createdAt: Long
    )

    /** One request that pulls conversation metadata plus their messages (RLS-scoped). */
    suspend fun fetchConversationSnapshot(limit: Int = 30): List<CloudConversation> {
        val select = "id,title,provider,model_id,created_at,updated_at," +
            "messages(id,role,content,action_summary,failed,created_at)"
        val body = pull("conversations?select=$select&order=updated_at.desc&limit=$limit") ?: return emptyList()
        val rows = runCatching { Json.decodeFromString<List<JsonObject>>(body) }.getOrDefault(emptyList())
        return rows.mapNotNull { row ->
            val id = row["id"]?.toString()?.trim('"') ?: return@mapNotNull null
            val messages = (row["messages"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { msgEl ->
                val msg = msgEl as? JsonObject ?: return@mapNotNull null
                CloudMessage(
                    id = msg["id"]?.toString()?.trim('"') ?: return@mapNotNull null,
                    role = msg["role"]?.toString()?.trim('"')?.uppercase() ?: "USER",
                    content = msg["content"]?.toString()?.trim('"') ?: "",
                    actionSummary = msg["action_summary"]?.toString()?.trim('"')?.takeIf { it != "null" },
                    failed = msg["failed"]?.toString() == "true",
                    createdAt = parseIso(msg["created_at"]?.toString()?.trim('"'))
                )
            } ?: emptyList()
            CloudConversation(
                id = id,
                title = row["title"]?.toString()?.trim('"') ?: "New chat",
                provider = row["provider"]?.toString()?.trim('"') ?: "openrouter",
                modelId = row["model_id"]?.toString()?.trim('"').orEmpty(),
                createdAt = parseIso(row["created_at"]?.toString()?.trim('"')),
                updatedAt = parseIso(row["updated_at"]?.toString()?.trim('"')),
                messages = messages
            )
        }
    }

    private fun parseIso(value: String?): Long {
        if (value.isNullOrBlank() || value == "null") return System.currentTimeMillis()
        return runCatching { java.time.Instant.parse(value).toEpochMilli() }
            .getOrDefault(System.currentTimeMillis())
    }

    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

    private fun iso(epochMillis: Long): String =
        java.time.Instant.ofEpochMilli(epochMillis).toString()

    private fun ConversationEntity.toJson() = buildJsonObject {
        put("id", id)
        put("title", title)
        put("provider", provider)
        put("model_id", modelId)
        put("created_at", iso(createdAt))
        put("updated_at", iso(updatedAt))
    }

    private fun MessageEntity.toJson() = buildJsonObject {
        put("id", id)
        put("conversation_id", conversationId)
        put("role", role.lowercase())
        put("content", content)
        if (actionSummary != null) put("action_summary", actionSummary)
        put("failed", failed)
        put("created_at", iso(createdAt))
    }

    private fun ActionLogEntity.toJson() = buildJsonObject {
        put("id", id)
        put("conversation_id", conversationId)
        put("tool_name", toolName)
        put("arguments", parseJsonOrNull(argumentsJson) ?: buildJsonObject { })
        put("result_summary", resultSummary)
        put("success", success)
        put("risk_level", riskLevel)
        put("created_at", iso(createdAt))
    }

    private fun parseJsonOrNull(raw: String): kotlinx.serialization.json.JsonElement? =
        runCatching { Json.parseToJsonElement(raw) }.getOrNull()
}
