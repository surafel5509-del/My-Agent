package com.myaiphone.local

import com.myaiphone.ai.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The wire contract between the app and the Cactus engine.
 *
 * Grounded in the published API:
 *  * `cactus_complete(model, messages_json, buffer, size, options_json, tools_json, …)`
 *    (engine `cactus-engine/cactus_engine.h`), where `tools_json` uses the OpenAI
 *    function form documented in `cactus/llms.txt`;
 *  * the response is a JSON object written into the buffer (the official Kotlin
 *    binding does `buffer.decodeToString().trimEnd('\u0000')` and the Python binding
 *    does `json.loads(buffer)`).
 *
 * The engine's response keys are not documented field-by-field, so the parser accepts
 * the spellings the upstream clients use and reports `Unparsable` with the raw JSON
 * instead of guessing. That failure is visible to the user, never hidden.
 */
object NeedleProtocol {

    /** OpenAI-form tools array expected by `cactus_complete`. */
    fun toolsJson(specs: List<ToolSpec>): String = buildJsonArray {
        specs.forEach { spec ->
            add(
                buildJsonObject {
                    put("type", "function")
                    put(
                        "function",
                        buildJsonObject {
                            put("name", spec.name)
                            put("description", spec.description)
                            put("parameters", spec.parameters)
                        }
                    )
                }
            )
        }
    }.toString()

    /** Chat turns in the OpenAI form the engine accepts. */
    fun messagesJson(turns: List<Pair<String, String>>): String = buildJsonArray {
        turns.forEach { (role, content) ->
            add(
                buildJsonObject {
                    put("role", role)
                    put("content", content)
                }
            )
        }
    }.toString()

    fun optionsJson(maxTokens: Int = 256, temperature: Double = 0.0): String = buildJsonObject {
        put("max_tokens", maxTokens)
        put("temperature", temperature)
    }.toString()

    fun parse(raw: String): NeedleOutcome {
        val trimmed = raw.trim().trimEnd('\u0000').trim()
        if (trimmed.isEmpty()) {
            return NeedleOutcome.Unparsable("", "The engine returned an empty buffer.")
        }
        val obj = runCatching {
            com.myaiphone.data.remote.Http.json.parseToJsonElement(trimmed) as? JsonObject
        }.getOrNull() ?: return NeedleOutcome.Unparsable(trimmed.take(600), "The response was not JSON.")

        val error = obj.stringOf("error", "error_message")
        if (!error.isNullOrBlank()) {
            return NeedleOutcome.Unparsable(trimmed.take(600), error)
        }

        val calls = obj.arrayOf("function_calls", "tool_calls")
        if (calls != null && calls.isNotEmpty()) {
            val call = parseCall(calls.first())
                ?: return NeedleOutcome.Unparsable(trimmed.take(600), "A tool call arrived without a name.")
            return call.copy(confidence = obj.doubleOf("confidence"))
        }

        val text = obj.stringOf("text", "response", "content", "message")
        if (!text.isNullOrBlank()) {
            return NeedleOutcome.Answer(text.trim(), trimmed.take(2000), obj.doubleOf("confidence"))
        }

        // A JSON object that carries none of the known keys is still not an answer.
        return NeedleOutcome.Unparsable(trimmed.take(600), "No text or tool call in the response.")
    }

    private fun parseCall(element: JsonElement): NeedleOutcome.ToolCall? {
        val obj = element as? JsonObject ?: return null
        val fn = obj["function"] as? JsonObject
        val name = fn?.stringOf("name") ?: obj.stringOf("name") ?: return null
        val argsElement = fn?.get("arguments") ?: obj["arguments"]
        return NeedleOutcome.ToolCall(
            name = name.trim(),
            arguments = arguments(argsElement),
            raw = element.toString().take(2000)
        )
    }

    /** Arguments may be a JSON object or a JSON string containing one. */
    fun arguments(element: JsonElement?): Map<String, String> {
        if (element == null || element is JsonNull) return emptyMap()
        val objectElement = when (element) {
            is JsonObject -> element
            is JsonPrimitive -> runCatching {
                com.myaiphone.data.remote.Http.json.parseToJsonElement(element.content) as? JsonObject
            }.getOrNull()
            else -> null
        } ?: return emptyMap()
        return objectElement.mapValues { (_, value) -> stringify(value) }
    }

    private fun stringify(value: JsonElement): String = when (value) {
        is JsonPrimitive -> if (value is JsonNull) "" else value.content
        else -> value.toString()
    }

    private fun JsonObject.stringOf(vararg keys: String): String? {
        keys.forEach { key ->
            val value = this[key] as? JsonPrimitive ?: return@forEach
            if (value is JsonNull) return@forEach
            val content = value.contentOrNull ?: value.jsonPrimitive.contentOrNull
            if (!content.isNullOrBlank() && content != "null") return content
        }
        return null
    }

    private fun JsonObject.doubleOf(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.arrayOf(vararg keys: String): JsonArray? {
        keys.forEach { key ->
            val array = this[key] as? JsonArray
            if (array != null) return array
        }
        return null
    }
}
