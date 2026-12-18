package com.myaiphone.local

import com.myaiphone.ai.ToolSpec
import com.myaiphone.phone.Schemas
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeedleProtocolTest {

    private val openApp = ToolSpec(
        name = "open_app",
        description = "Open an installed application",
        parameters = Schemas.obj(required = listOf("name"), props = mapOf("name" to Schemas.string("App name")))
    )

    @Test
    fun `tools are sent in the OpenAI function form`() {
        val json = NeedleProtocol.toolsJson(listOf(openApp)).let {
            com.myaiphone.data.remote.Http.json.parseToJsonElement(it).jsonArray
        }
        assertEquals(1, json.size)
        val tool = json[0].jsonObject
        assertEquals("function", tool["type"]!!.jsonPrimitive.content)
        val fn = tool["function"]!!.jsonObject
        assertEquals("open_app", fn["name"]!!.jsonPrimitive.content)
        assertEquals("object", fn["parameters"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `messages keep their roles`() {
        val json = NeedleProtocol.messagesJson(listOf("user" to "open settings", "assistant" to "ok"))
            .let { com.myaiphone.data.remote.Http.json.parseToJsonElement(it).jsonArray }
        assertEquals(2, json.size)
        assertEquals("user", json[0].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parses a constrained tool call with object arguments`() {
        val raw = """{"function_calls":[{"name":"open_app","arguments":{"name":"Settings"}}],"confidence":0.91}"""
        val outcome = NeedleProtocol.parse(raw)
        assertTrue(outcome is NeedleOutcome.ToolCall)
        val call = outcome as NeedleOutcome.ToolCall
        assertEquals("open_app", call.name)
        assertEquals("Settings", call.arguments["name"])
        assertEquals(0.91, call.confidence!!, 0.0001)
    }

    @Test
    fun `parses a tool call whose arguments are a JSON string`() {
        val raw = """{"tool_calls":[{"function":{"name":"set_brightness","arguments":"{\"level\":40}"}}]}"""
        val outcome = NeedleProtocol.parse(raw) as NeedleOutcome.ToolCall
        assertEquals("set_brightness", outcome.name)
        assertEquals("40", outcome.arguments["level"])
    }

    @Test
    fun `parses a plain answer`() {
        val outcome = NeedleProtocol.parse("""{"text":"The battery is 62 percent."}""")
        assertTrue(outcome is NeedleOutcome.Answer)
        assertEquals("The battery is 62 percent.", (outcome as NeedleOutcome.Answer).text)
    }

    @Test
    fun `engine errors are surfaced, not hidden`() {
        val outcome = NeedleProtocol.parse("""{"error":"model not loaded"}""")
        assertTrue(outcome is NeedleOutcome.Unparsable)
        assertTrue((outcome as NeedleOutcome.Unparsable).reason.contains("model not loaded"))
    }

    @Test
    fun `garbage and empty buffers are unparsable`() {
        assertTrue(NeedleProtocol.parse("") is NeedleOutcome.Unparsable)
        assertTrue(NeedleProtocol.parse("<html>") is NeedleOutcome.Unparsable)
        assertTrue(NeedleProtocol.parse("""{"unexpected":true}""") is NeedleOutcome.Unparsable)
    }

    @Test
    fun `tool call without a name is rejected`() {
        val outcome = NeedleProtocol.parse("""{"function_calls":[{"arguments":{"a":"b"}}]}""")
        assertFalse(outcome is NeedleOutcome.ToolCall)
        assertTrue(outcome is NeedleOutcome.Unparsable)
    }
}
