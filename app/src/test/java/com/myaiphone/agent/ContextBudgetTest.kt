package com.myaiphone.agent

import com.myaiphone.ai.WireFunction
import com.myaiphone.ai.WireMessage
import com.myaiphone.ai.WireToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBudgetTest {

    private fun user(text: String) = WireMessage("user", text)

    @Test
    fun keepsEverythingWhenInsideBudget() {
        val history = listOf(user("hello"), WireMessage("assistant", "hi there"))
        assertEquals(history, ContextBudget.trim(history, 10_000))
    }

    @Test
    fun dropsOldestTurnsFirst() {
        val history = (1..20).map { user("message $it") }
        val trimmed = ContextBudget.trim(history, 400)
        assertTrue(trimmed.isNotEmpty())
        assertTrue(trimmed.size < history.size)
        assertEquals("message 20", trimmed.last().content)
        // Ordering must be preserved.
        assertEquals(trimmed, trimmed.sortedBy { it.content.substringAfter("message ").toInt() })
    }

    @Test
    fun neverStartsWithAnOrphanToolResult() {
        val history = listOf(
            WireMessage("assistant", "", toolCalls = listOf(
                WireToolCall("c1", function = WireFunction("press_back", "{}"))
            )),
            WireMessage("tool", "SUCCESS: went back", toolCallId = "c1", name = "press_back"),
            user("thanks")
        )
        // A budget that fits only the tool result and the user turn.
        val trimmed = ContextBudget.trim(history, 90)
        assertFalse(trimmed.first().role == "tool")
        assertEquals("thanks", trimmed.last().content)
    }

    @Test
    fun toolCallArgumentsCountTowardTheBudget() {
        val heavy = WireMessage(
            "assistant", "",
            toolCalls = listOf(WireToolCall("c1", function = WireFunction("enter_text", "x".repeat(5_000))))
        )
        assertTrue(ContextBudget.cost(heavy) >= 5_000)
        val trimmed = ContextBudget.trim(listOf(heavy, user("ok")), 1_000)
        assertEquals(listOf("ok"), trimmed.map { it.content })
    }

    @Test
    fun tokenEstimateIsRoughlyFourCharsPerToken() {
        assertEquals(1, ContextBudget.estimateTokens("abc"))
        assertEquals(25, ContextBudget.estimateTokens("a".repeat(100)))
    }
}
