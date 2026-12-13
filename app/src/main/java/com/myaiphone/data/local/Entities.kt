package com.myaiphone.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val provider: String,
    val modelId: String,
    val createdAt: Long,
    val updatedAt: Long,
    val cloudSynced: Boolean = false
)

enum class MessageRole { USER, ASSISTANT, SYSTEM, TOOL }

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("conversationId")]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: String,
    val content: String,
    val createdAt: Long,
    /** Serialized JSON of the model's tool calls for this turn (assistant messages only). */
    val toolCallsJson: String? = null,
    /** For TOOL messages: which tool call produced this result. */
    val toolCallId: String? = null,
    /** Short human-readable summary of executed actions, shown under the bubble. */
    val actionSummary: String? = null,
    val failed: Boolean = false,
    val cloudSynced: Boolean = false
)

@Entity(tableName = "action_logs")
data class ActionLogEntity(
    @PrimaryKey val id: String,
    val conversationId: String?,
    val toolName: String,
    val argumentsJson: String,
    val resultSummary: String,
    val success: Boolean,
    val createdAt: Long,
    val riskLevel: String,
    val cloudSynced: Boolean = false
)
