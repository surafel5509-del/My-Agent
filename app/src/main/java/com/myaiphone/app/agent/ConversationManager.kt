package com.myaiphone.app.agent

import com.myaiphone.app.data.LocalDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Builds a bounded recent-message context and preserves OpenAI-compatible tool result pairs. */
class ConversationManager(private val database: LocalDatabase) {
    fun buildMessages(
        conversationId: Long,
        systemPrompt: String,
        overrideLastUserMessage: String? = null
    ): List<JSONObject> {
        val result = ArrayList<JSONObject>()
        val system = StringBuilder(systemPrompt)
        database.memory(conversationId)?.takeIf { it.isNotBlank() }?.let {
            system.append("\n\nLocal memory explicitly saved for this conversation:\n").append(it.take(3000))
        }
        result.add(JSONObject().put("role", "system").put("content", system.toString()))

        val all = database.messages(conversationId, MAX_STORED_CONTEXT)
        val lastUserMessageId = all.lastOrNull { it.role == "user" }?.id
        val recent = ArrayList<JSONObject>()
        var totalChars = 0
        for (message in all.asReversed()) {
            if (recent.size >= MAX_CONTEXT_MESSAGES || totalChars >= MAX_CONTEXT_CHARS) break
            val content = message.content.take(MAX_MESSAGE_CHARS)
            val item = JSONObject().put("role", message.role).put("content", content)
            if (message.role == "assistant" && !message.toolCallsJson.isNullOrBlank()) {
                try { item.put("tool_calls", JSONArray(message.toolCallsJson)) } catch (_: Exception) { continue }
            }
            if (message.role == "tool") {
                if (message.toolCallId.isNullOrBlank() || message.toolName.isNullOrBlank()) continue
                item.put("tool_call_id", message.toolCallId)
                item.put("name", message.toolName)
            }
            if (message.role == "user" && overrideLastUserMessage != null && message.id == lastUserMessageId) {
                item.put("content", overrideLastUserMessage.take(MAX_MESSAGE_CHARS))
            }
            totalChars += item.optString("content").length
            recent.add(item)
        }
        recent.reverse()
        pruneUnmatchedToolMessages(recent)
        result.addAll(recent)
        return result
    }

    private fun pruneUnmatchedToolMessages(messages: MutableList<JSONObject>) {
        // A process stop may occur while the app is awaiting a confirmation. Remove any orphaned
        // tool call/result pair before making another request, rather than sending malformed history.
        var index = 0
        while (index < messages.size) {
            val item = messages[index]
            val calls = item.optJSONArray("tool_calls")
            if (item.optString("role") == "assistant" && calls != null) {
                val expectedIds = HashSet<String>()
                for (i in 0 until calls.length()) calls.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }?.let(expectedIds::add)
                val matchedIds = HashSet<String>()
                var next = index + 1
                while (next < messages.size && messages[next].optString("role") == "tool") {
                    val id = messages[next].optString("tool_call_id")
                    if (id in expectedIds) matchedIds.add(id)
                    next++
                }
                if (expectedIds.isEmpty() || matchedIds.size != expectedIds.size) {
                    messages.removeAt(index)
                    while (index < messages.size && messages[index].optString("role") == "tool") messages.removeAt(index)
                } else index = next
                continue
            }
            if (item.optString("role") == "tool") {
                messages.removeAt(index)
                continue
            }
            index++
        }
    }

    companion object {
        private const val MAX_STORED_CONTEXT = 80
        private const val MAX_CONTEXT_MESSAGES = 28
        private const val MAX_MESSAGE_CHARS = 5000
        private const val MAX_CONTEXT_CHARS = 18_000
    }
}
