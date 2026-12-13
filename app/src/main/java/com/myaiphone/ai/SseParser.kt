package com.myaiphone.ai

/**
 * Tolerant parser for the normalized server-sent events emitted by the
 * `ai-chat` Edge Function. Unknown lines are ignored rather than fatal.
 */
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
    fun extractDelta(json: String): String? = runCatching {
        val obj = com.myaiphone.data.remote.Http.json.parseToJsonElement(json)
            .let { it as? kotlinx.serialization.json.JsonObject } ?: return null
        val choices = obj["choices"] as? kotlinx.serialization.json.JsonArray ?: return null
        val first = choices.firstOrNull() as? kotlinx.serialization.json.JsonObject ?: return null
        val delta = first["delta"] as? kotlinx.serialization.json.JsonObject ?: return null
        (delta["content"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    }.getOrNull()
}
