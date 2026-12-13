package com.myaiphone.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SseParserTest {

    @Test
    fun `delta events are parsed`() {
        val event = SseParser.parseLine("""data: {"delta":"Hello"}""")
        assertEquals("Hello", event?.delta)
    }

    @Test
    fun `done events are parsed`() {
        val event = SseParser.parseLine("""data: {"done":true,"finish_reason":"stop"}""")
        assertTrue(event?.done == true)
        assertEquals("stop", event?.finishReason)
    }

    @Test
    fun `raw DONE marker terminates the stream`() {
        assertTrue(SseParser.parseLine("data: [DONE]")?.done == true)
        assertTrue(SseParser.parseLine("[DONE]")?.done == true)
    }

    @Test
    fun `comments and blanks are ignored`() {
        assertNull(SseParser.parseLine(""))
        assertNull(SseParser.parseLine(": keep-alive"))
    }

    @Test
    fun `malformed json is ignored instead of crashing`() {
        assertNull(SseParser.parseLine("data: {not json"))
    }

    @Test
    fun `tool calls in the final event are parsed`() {
        val event = SseParser.parseLine(
            """data: {"done":true,"tool_calls":[{"id":"c1","function":{"name":"press_back","arguments":"{}"}}]}"""
        )
        assertEquals("press_back", event?.toolCalls?.first()?.function?.name)
    }

    @Test
    fun `fallback extractor reads openai style chunks`() {
        val json = """{"choices":[{"delta":{"content":"Hi"}}]}"""
        assertEquals("Hi", SseParser.extractDelta(json))
    }

    @Test
    fun `catalog json from the gateway decodes`() {
        val json = """
            {
              "provider": "openrouter",
              "verification": "pricing_metadata",
              "models": [
                {"id":"a:free","name":"A","free":true,"prompt_price_per_million":0,"completion_price_per_million":0,
                 "context_length":8192,"supports_tools":true},
                {"id":"b","name":"B","free":false,"prompt_price_per_million":1.5,"completion_price_per_million":2.0}
              ]
            }
        """.trimIndent()
        val catalog = com.myaiphone.data.remote.Http.json.decodeFromString<ModelCatalog>(json)
        assertEquals(FreeVerification.PRICING_METADATA, catalog.freeVerification)
        assertEquals(2, catalog.models.size)
        assertTrue(catalog.models.first().free)
        assertEquals(FreeVerification.UNAVAILABLE, ModelCatalog(verification = "something_new").freeVerification)
    }
}
