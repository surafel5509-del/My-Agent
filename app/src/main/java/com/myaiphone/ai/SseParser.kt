package com.myaiphone.ai

/**
 * Tolerant parser for the normalized server-sent events emitted by the
 * `ai-chat` Edge Function. Unknown lines are ignored rather than fatal.
 */
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object SseParser {

    fun parseLine(raw: String): StreamEvent? {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith(":")) return null
        if (line == "[DONE]") return StreamEvent(done = true)
        val payload = if (line.startsWith("data:")) line.removePrefix("data:").trim() else line
        if (payload.isEmpty() || payload == "[DONE]") {
            return if (payload.isEmpty()) null else StreamEvent(done = true)
        }
        return runCatching {
            com.myaiphone.data.remote.Http.json.decodeFromString<StreamEvent>(payload)
        }.getOrNull()
    }

    /** Extracts the text portion of a raw OpenAI-compatible chunk (defensive fallback). */
    fun extractDelta(json: String): String? {
        val element = runCatching {
            com.myaiphone.data.remote.Http.json.parseToJsonElement(json)
        }.getOrNull() ?: return null
        val obj = element as? JsonObject ?: return null
        val choices = obj["choices"] as? JsonArray ?: return null
        val first = choices.firstOrNull() as? JsonObject ?: return null
        val delta = first["delta"] as? JsonObject ?: return null
        return (delta["content"] as? JsonPrimitive)?.contentOrNull
    }
}
