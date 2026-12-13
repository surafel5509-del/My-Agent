package com.myaiphone.integrations

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Validator for MCP tool input schemas.
 *
 * It is deliberately a different rule set from [com.myaiphone.phone.ToolValidator]:
 * phone tools are closed-world and reject unknown keys, while MCP servers publish
 * richer schemas (nested objects, arrays, nullable fields) and validate the rest
 * themselves. Here we enforce what the server publishes: required keys, declared
 * types, enums — and reject unknown keys only when the schema closes the object.
 */
object McpSchema {

    /** Returns a human readable reason, or null when the arguments are acceptable. */
    fun validate(schema: JsonObject, args: JsonObject): String? {
        val properties = schema["properties"] as? JsonObject
        val required = (schema["required"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .orEmpty()

        for (key in required) {
            val value = args[key]
            if (value == null || (value is JsonPrimitive && value is kotlinx.serialization.json.JsonNull)) {
                return "Missing required argument \"$key\""
            }
        }

        val closed = (schema["additionalProperties"] as? JsonPrimitive)?.booleanOrNull == false
        if (closed && properties != null) {
            val unknown = args.keys.firstOrNull { it !in properties }
            if (unknown != null) return "Unexpected argument \"$unknown\""
        }

        if (properties == null) return null

        for ((key, value) in args) {
            val spec = properties[key] as? JsonObject ?: continue
            val type = (spec["type"] as? JsonPrimitive)?.contentOrNull
            val problem = when (type) {
                "string" -> if (value !is JsonPrimitive || !value.isString) "must be a string" else null
                "integer" -> if (value !is JsonPrimitive || value.isString || value.intOrNull == null) "must be an integer" else null
                "number" -> if (value !is JsonPrimitive || value.isString || value.doubleOrNull == null) "must be a number" else null
                "boolean" -> if (value !is JsonPrimitive || value.isString || value.booleanOrNull == null) "must be true or false" else null
                "array" -> if (value !is JsonArray) "must be a list" else null
                "object" -> if (value !is JsonObject) "must be an object" else null
                else -> null
            }
            if (problem != null) return "Argument \"$key\" $problem"

            if (type == "string" && value is JsonPrimitive) {
                val allowed = (spec["enum"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                if (allowed.isNotEmpty() && value.content !in allowed) {
                    return "\"$key\" must be one of ${allowed.joinToString()}"
                }
            }
        }
        return null
    }
}
