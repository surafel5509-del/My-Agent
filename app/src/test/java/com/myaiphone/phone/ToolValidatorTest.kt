package com.myaiphone.phone

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolValidatorTest {

    private val def = ToolDefinition(
        name = "set_volume",
        description = "test tool",
        parameters = Schemas.obj(
            required = listOf("percent"),
            props = mapOf(
                "percent" to Schemas.integer("volume", 0, 100),
                "stream" to Schemas.string("stream", enum = listOf("media", "ring"))
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { "set volume" },
        execute = { ToolResult.ok("ok") }
    )

    private fun args(vararg pairs: Pair<String, JsonPrimitive>): JsonObject = buildJsonObject {
        pairs.forEach { (k, v) -> put(k, v) }
    }

    @Test
    fun `valid arguments pass`() {
        assertTrue(ToolValidator.validate(def, args("percent" to JsonPrimitive(40))) is Validation.Valid)
        assertTrue(
            ToolValidator.validate(def, args("percent" to JsonPrimitive(100), "stream" to JsonPrimitive("ring")))
                is Validation.Valid
        )
    }

    @Test
    fun `missing required argument fails`() {
        val result = ToolValidator.validate(def, args())
        assertTrue(result is Validation.Invalid && result.reason.contains("percent"))
    }

    @Test
    fun `unknown argument fails`() {
        val result = ToolValidator.validate(def, args("percent" to JsonPrimitive(10), "gain" to JsonPrimitive(3)))
        assertTrue(result is Validation.Invalid && result.reason.contains("gain"))
    }

    @Test
    fun `wrong type fails`() {
        val result = ToolValidator.validate(def, args("percent" to JsonPrimitive("loud")))
        assertTrue(result is Validation.Invalid)
    }

    @Test
    fun `out of range fails`() {
        assertTrue(ToolValidator.validate(def, args("percent" to JsonPrimitive(140))) is Validation.Invalid)
        assertTrue(ToolValidator.validate(def, args("percent" to JsonPrimitive(-1))) is Validation.Invalid)
    }

    @Test
    fun `unknown enum value fails`() {
        val result = ToolValidator.validate(
            def,
            args("percent" to JsonPrimitive(10), "stream" to JsonPrimitive("microphone"))
        )
        assertTrue(result is Validation.Invalid)
    }
}
