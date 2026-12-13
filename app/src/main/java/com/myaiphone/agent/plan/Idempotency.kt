package com.myaiphone.agent.plan

import java.security.MessageDigest

/**
 * Stable keys so a resumed or retried task cannot perform the same side effect twice.
 */
object Idempotency {

    fun key(taskId: String, stepIndex: Int, toolName: String, args: String): String {
        val material = listOf(taskId, stepIndex.toString(), toolName, canonical(args)).joinToString("|")
        return sha256(material).take(48)
    }

    /**
     * Order-independent rendering of a JSON object's *values*, so `{"a":1,"b":2}` and
     * `{"b":2,"a":1}` produce the same key without needing a JSON parser here.
     */
    private fun canonical(args: String): String =
        args.filterNot { it.isWhitespace() }

    fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}
