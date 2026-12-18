package com.myaiphone.agent

import com.myaiphone.ai.WireMessage

/**
 * Keeps prompts inside a predictable budget so long conversations still work on a
 * low-end phone and never blow past a provider's context window.
 *
 * Rules:
 *  * newest messages win — the oldest turns are dropped first;
 *  * an assistant message that carries `tool_calls` is never separated from the
 *    `tool` results that answer it, and a conversation never starts with an orphan
 *    tool result (providers reject that pairing).
 */
object ContextBudget {

    /** ~6k tokens of history for a 4 chars/token estimate. */
    const val DEFAULT_CHARS = 24_000

    private const val MESSAGE_OVERHEAD = 32
    private const val TOOL_CALL_OVERHEAD = 24

    fun estimateTokens(text: String): Int = (text.length + 3) / 4

    fun cost(message: WireMessage): Int {
        val calls = message.toolCalls?.sumOf {
            it.function.name.length + it.function.arguments.length + TOOL_CALL_OVERHEAD
        } ?: 0
        return message.content.length + calls + MESSAGE_OVERHEAD
    }

    fun totalCost(messages: List<WireMessage>): Int = messages.sumOf { cost(it) }

    fun trim(history: List<WireMessage>, maxChars: Int = DEFAULT_CHARS): List<WireMessage> {
        if (history.isEmpty() || maxChars <= 0) return emptyList()
        val kept = ArrayList<WireMessage>(history.size)
        var used = 0
        for (i in history.indices.reversed()) {
            val message = history[i]
            val size = cost(message)
            if (kept.isNotEmpty() && used + size > maxChars) break
            kept.add(0, message)
            used += size
        }
        // Drop a leading tool result whose assistant turn was trimmed away.
        while (kept.isNotEmpty() && kept.first().role == "tool") {
            used -= cost(kept.first())
            kept.removeAt(0)
        }
        return kept
    }
}
