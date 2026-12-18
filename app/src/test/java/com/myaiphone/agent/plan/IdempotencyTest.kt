package com.myaiphone.agent.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class IdempotencyTest {

    @Test
    fun `same call yields the same key`() {
        val a = Idempotency.key("task-1", 2, "GITHUB_CREATE_AN_ISSUE", """{"title":"Fix"}""")
        val b = Idempotency.key("task-1", 2, "GITHUB_CREATE_AN_ISSUE", """{"title":"Fix"}""")
        assertEquals(a, b)
    }

    @Test
    fun `whitespace differences do not change the key`() {
        val a = Idempotency.key("t", 0, "tool", """{"a":1}""")
        val b = Idempotency.key("t", 0, "tool", "{ \"a\" : 1 }")
        assertEquals(a, b)
    }

    @Test
    fun `different step or payload changes the key`() {
        val base = Idempotency.key("t", 0, "tool", """{"a":1}""")
        assertNotEquals(base, Idempotency.key("t", 1, "tool", """{"a":1}"""))
        assertNotEquals(base, Idempotency.key("t", 0, "other", """{"a":1}"""))
        assertNotEquals(base, Idempotency.key("t", 0, "tool", """{"a":2}"""))
    }

    @Test
    fun `key length is bounded for storage`() {
        assertEquals(48, Idempotency.key("t", 0, "tool", "{}").length)
    }
}
