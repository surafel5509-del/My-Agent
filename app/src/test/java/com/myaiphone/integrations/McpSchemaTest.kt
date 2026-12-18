package com.myaiphone.integrations

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class McpSchemaTest {

    private val issueSchema = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("owner", buildJsonObject { put("type", "string") })
                put("repo", buildJsonObject { put("type", "string") })
                put("issue_number", buildJsonObject { put("type", "integer") })
                put(
                    "labels",
                    buildJsonObject {
                        put("type", "array")
                        put(
                            "items",
                            buildJsonObject { put("type", "string") }
                        )
                    }
                )
                put(
                    "state",
                    buildJsonObject {
                        put("type", "string")
                        put(
                            "enum",
                            buildJsonArray { add(JsonPrimitive("open")); add(JsonPrimitive("closed")) }
                        )
                    }
                )
            }
        )
        put("required", buildJsonArray { add(JsonPrimitive("owner")); add(JsonPrimitive("repo")) })
    }

    @Test
    fun `valid arguments pass`() {
        val args = buildJsonObject {
            put("owner", "surafel5509-del")
            put("repo", "My-Agent")
            put("issue_number", 12)
        }
        assertNull(McpSchema.validate(issueSchema, args))
    }

    @Test
    fun `missing required argument is rejected`() {
        val args = buildJsonObject { put("owner", "me") }
        assertEquals("Missing required argument \"repo\"", McpSchema.validate(issueSchema, args))
    }

    @Test
    fun `explicit null counts as missing`() {
        val args = buildJsonObject {
            put("owner", "me")
            put("repo", JsonNull)
        }
        assertNotNull(McpSchema.validate(issueSchema, args))
    }

    @Test
    fun `wrong primitive type is rejected`() {
        val args = buildJsonObject {
            put("owner", "me")
            put("repo", "repo")
            put("issue_number", "twelve")
        }
        assertEquals(
            "Argument \"issue_number\" must be an integer",
            McpSchema.validate(issueSchema, args)
        )
    }

    @Test
    fun `array arguments are accepted for array schemas`() {
        val args = buildJsonObject {
            put("owner", "me")
            put("repo", "repo")
            put("labels", buildJsonArray { add(JsonPrimitive("bug")) })
        }
        assertNull(McpSchema.validate(issueSchema, args))
    }

    @Test
    fun `enum values are enforced`() {
        val args = buildJsonObject {
            put("owner", "me")
            put("repo", "repo")
            put("state", "merged")
        }
        val reason = McpSchema.validate(issueSchema, args)
        assertNotNull(reason)
        assert(reason!!.contains("must be one of"))
    }

    @Test
    fun `open schemas tolerate extra keys but closed ones do not`() {
        val extra = buildJsonObject {
            put("owner", "me")
            put("repo", "repo")
            put("unexpected", "value")
        }
        assertNull(McpSchema.validate(issueSchema, extra))

        val closed = buildJsonObject {
            put("type", "object")
            put("additionalProperties", JsonPrimitive(false))
            put("properties", buildJsonObject { put("owner", buildJsonObject { put("type", "string") }) })
        }
        val closedArgs = buildJsonObject {
            put("owner", "me")
            put("unexpected", "value")
        }
        assertEquals(
            "Unexpected argument \"unexpected\"",
            McpSchema.validate(closed, closedArgs)
        )
    }

    @Test
    fun `schema without properties accepts anything required-free`() {
        val empty = buildJsonObject { put("type", "object") }
        assertNull(McpSchema.validate(empty, buildJsonObject { put("anything", "ok") }))
    }
}
