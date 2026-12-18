package com.myaiphone.phone

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Structured result of every phone action. Never says "success" unless it happened. */
data class ToolResult(
    val success: Boolean,
    val message: String,
    val data: Map<String, String> = emptyMap()
) {
    fun toJson(): JsonObject = kotlinx.serialization.json.buildJsonObject {
        put("success", JsonPrimitive(success))
        put("message", JsonPrimitive(message))
        if (data.isNotEmpty()) {
            put("data", JsonObject(data.mapValues { JsonPrimitive(it.value) }))
        }
    }

    companion object {
        fun ok(message: String, vararg data: Pair<String, String>) = ToolResult(true, message, data.toMap())
        fun fail(message: String, vararg data: Pair<String, String>) = ToolResult(false, message, data.toMap())
    }
}

/** How much damage an action can do, driving the confirmation gate. */
enum class RiskLevel(val wire: String) {
    SAFE("safe"),
    SENSITIVE("sensitive");

    companion object {
        fun fromWire(value: String?): RiskLevel =
            entries.firstOrNull { it.wire == value } ?: SAFE
    }
}

class ToolArguments(private val json: JsonObject) {
    fun string(key: String): String? =
        (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: (json[key] as? JsonPrimitive)?.contentOrNullSafe()

    fun int(key: String): Int? = (json[key] as? JsonPrimitive)?.intOrNull
    fun double(key: String): Double? = (json[key] as? JsonPrimitive)?.doubleOrNull
    fun bool(key: String): Boolean? = (json[key] as? JsonPrimitive)?.booleanOrNull
    fun has(key: String): Boolean = json.containsKey(key)

    /** The original validated JSON, needed by tools whose arguments are nested. */
    fun raw(): JsonObject = json
    fun keys(): Set<String> = json.keys

    private fun JsonPrimitive.contentOrNullSafe(): String? = runCatching { content }.getOrNull()
}

data class ToolDefinition(
    val name: String,
    val description: String,
    val parameters: JsonObject,
    val risk: RiskLevel,
    /** Human readable sentence shown in the confirmation dialog. */
    val summarize: (ToolArguments) -> String,
    val execute: suspend (ToolArguments) -> ToolResult
)
