package com.myaiphone.phone

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Pure JSON-Schema subset validator for tool arguments. No Android dependencies, so it
 * is fully unit-tested and the same rules guard every tool call.
 */
object ToolValidator {

    fun validate(def: ToolDefinition, args: JsonObject): Validation {
        val schema = def.parameters
        val props = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
        val required = (schema["required"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.stringOrNull() } ?: emptyList()

        for (key in required) {
            if (!args.containsKey(key)) {
                return Validation.Invalid("Missing required argument \"$key\"")
            }
        }
        for ((key, value) in args) {
            val spec = props[key] as? JsonObject
                ?: return Validation.Invalid("Unexpected argument \"$key\" for ${def.name}")
            val prim = value as? JsonPrimitive
                ?: return Validation.Invalid("Argument \"$key\" must be a simple value")
            val type = (spec["type"] as? JsonPrimitive)?.content
            val ok = when (type) {
                "string" -> prim.isString
                "integer" -> !prim.isString && prim.intOrNull != null
                "number" -> !prim.isString && prim.doubleOrNull != null
                "boolean" -> !prim.isString && prim.booleanOrNull != null
                else -> true
            }
            if (!ok) return Validation.Invalid("Argument \"$key\" must be of type $type")

            val enumValues = (spec["enum"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.stringOrNull() }
            if (!enumValues.isNullOrEmpty() && prim.isString && prim.content !in enumValues) {
                return Validation.Invalid("\"$key\" must be one of ${enumValues.joinToString()}")
            }
            if (type == "integer") {
                val v = prim.intOrNull ?: 0
                val min = (spec["minimum"] as? JsonPrimitive)?.intOrNull
                val max = (spec["maximum"] as? JsonPrimitive)?.intOrNull
                if (min != null && v < min) return Validation.Invalid("\"$key\" must be >= $min")
                if (max != null && v > max) return Validation.Invalid("\"$key\" must be <= $max")
            }
        }
        return Validation.Valid(ToolArguments(args))
    }

    private fun JsonPrimitive.stringOrNull(): String? = runCatching { content }.getOrNull()
}
