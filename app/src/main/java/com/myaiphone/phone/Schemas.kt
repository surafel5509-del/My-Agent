package com.myaiphone.phone

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Tiny JSON-Schema helpers for the tool allowlist. The schema string is what the
 * model sees; [PhoneActionManager] validates arguments against the same schema
 * before any Android API is touched.
 */
object Schemas {

    fun obj(required: List<String> = emptyList(), props: Map<String, JsonObject> = emptyMap()): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", JsonObject(props))
            if (required.isNotEmpty()) put("required", JsonArray(required.map { JsonPrimitive(it) }))
            put("additionalProperties", JsonPrimitive(false))
        }

    fun string(desc: String, enum: List<String>? = null, defaultValue: String? = null): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("string"))
            put("description", JsonPrimitive(desc))
            enum?.let { put("enum", JsonArray(it.map { v -> JsonPrimitive(v) })) }
            defaultValue?.let { put("default", JsonPrimitive(it)) }
        }

    fun integer(desc: String, min: Int? = null, max: Int? = null): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("integer"))
        put("description", JsonPrimitive(desc))
        min?.let { put("minimum", JsonPrimitive(it)) }
        max?.let { put("maximum", JsonPrimitive(it)) }
    }

    fun number(desc: String, min: Double? = null, max: Double? = null): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("number"))
        put("description", JsonPrimitive(desc))
        min?.let { put("minimum", JsonPrimitive(it)) }
        max?.let { put("maximum", JsonPrimitive(it)) }
    }

    fun boolean(desc: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("boolean"))
        put("description", JsonPrimitive(desc))
    }
}
