package com.myaiphone.data.repo

import com.myaiphone.ai.WireMessage
import com.myaiphone.data.local.ConversationDao
import com.myaiphone.data.local.ConversationEntity
import com.myaiphone.data.local.MessageDao
import com.myaiphone.data.local.MessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import java.util.UUID

/** Local-first conversation storage. The cloud mirror is best-effort. */
class ConversationRepository(
    private val conversations: ConversationDao,
    private val messages: MessageDao
) {
    fun observeConversations(): Flow<List<ConversationEntity>> = conversations.observeAll()

    fun observeConversation(id: String): Flow<ConversationEntity?> = conversations.observeById(id)

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        messages.observe(conversationId)

    suspend fun conversation(id: String): ConversationEntity? = conversations.byId(id)

    suspend fun create(
        title: String,
        provider: String,
        modelId: String,
        id: String = UUID.randomUUID().toString()
    ): ConversationEntity {
        val now = System.currentTimeMillis()
        val entity = ConversationEntity(
            id = id,
            title = title.ifBlank { "New chat" },
            provider = provider,
            modelId = modelId,
            createdAt = now,
            updatedAt = now
        )
        conversations.upsert(entity)
        return entity
    }

    suspend fun addMessage(
        conversationId: String,
        role: String,
        content: String,
        toolCallsJson: String? = null,
        toolCallId: String? = null,
        actionSummary: String? = null,
        failed: Boolean = false
    ): MessageEntity {
        val now = System.currentTimeMillis()
        val entity = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            role = role,
            content = content,
            createdAt = now,
            toolCallsJson = toolCallsJson,
            toolCallId = toolCallId,
            actionSummary = actionSummary,
            failed = failed
        )
        messages.upsert(entity)
        return entity
    }

    suspend fun touch(conversationId: String, provider: String, modelId: String) {
        val existing = conversations.byId(conversationId)
        conversations.touch(conversationId, System.currentTimeMillis(), modelId, provider)
        if (existing != null && existing.title == "New chat") {
            val first = messages.all(conversationId).firstOrNull { it.role == "USER" }
            if (first != null) {
                conversations.rename(
                    conversationId,
                    first.content.trim().take(48).ifBlank { "New chat" },
                    System.currentTimeMillis()
                )
            }
        }
    }

    suspend fun rename(conversationId: String, title: String) {
        conversations.rename(conversationId, title.trim().take(80).ifBlank { "New chat" }, System.currentTimeMillis())
    }

    suspend fun delete(conversationId: String) {
        messages.deleteFor(conversationId)
        conversations.delete(conversationId)
    }

    suspend fun deleteAll() {
        conversations.deleteAll()
    }

    /** Converts stored messages into provider history, keeping only what the model needs. */
    suspend fun wireHistory(conversationId: String, limit: Int = 24): List<WireMessage> {
        val stored = messages.recent(conversationId, limit).reversed()
        return stored.mapNotNull { msg ->
            val role = when (msg.role) {
                "USER" -> "user"
                "ASSISTANT" -> "assistant"
                "TOOL" -> "tool"
                else -> null
            } ?: return@mapNotNull null
            val toolCalls = msg.toolCallsJson?.let { json ->
                runCatching {
                    Json.decodeFromString<List<com.myaiphone.ai.WireToolCall>>(json)
                }.getOrNull()
            }
            WireMessage(
                role = role,
                content = msg.content,
                toolCallId = msg.toolCallId,
                toolCalls = toolCalls
            )
        }
    }
}
