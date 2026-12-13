package com.myaiphone.core

import com.myaiphone.ai.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for the validation rules behind the optional API-key settings. */
class KeyRulesTest {

    @Test
    fun sanitizeStripsWhitespaceAndJunk() {
        assertEquals("sk-or-abcdefghijklmnop", KeyRules.sanitize("  sk-or-abcdefghijklmnop \n"))
        assertEquals("gsk_1234567890123456789", KeyRules.sanitize("gsk_1234567890123456789"))
        // Non-printable characters (e.g. a stray newline inside a paste) are removed.
        assertEquals("abc123", KeyRules.sanitize("abc\n123"))
        assertEquals("", KeyRules.sanitize(null))
    }

    @Test
    fun shortKeysAreRejected() {
        assertFalse(KeyRules.looksValid(""))
        assertFalse(KeyRules.looksValid("short"))
        assertFalse(KeyRules.looksValid("sk-or-1234567890"))            // 16 chars
        assertTrue(KeyRules.looksValid("sk-or-1234567890abcdefgh"))     // 25 chars
    }

    @Test
    fun keysWithInnerSpacesAreRejected() {
        assertFalse(KeyRules.looksValid("sk-or-1234 5678 9012 3456"))
        assertTrue(KeyRules.looksValid("gsk_example0000000000000000000000000000"))
    }

    @Test
    fun prefixCheckIsAdvisoryOnly() {
        assertTrue(KeyRules.prefixMatches(Provider.OPENROUTER, "sk-or-v1-abc"))
        assertFalse(KeyRules.prefixMatches(Provider.OPENROUTER, "gsk_abc"))
        assertTrue(KeyRules.prefixMatches(Provider.GROQ, "gsk_abc"))
        assertFalse(KeyRules.prefixMatches(Provider.GROQ, "sk-or-abc"))
    }

    @Test
    fun maskingKeepsOnlyEdges() {
        val key = "sk-or-v1-example0000000000000000000000000000000000000000000000000000abcd"
        val masked = KeyRules.mask(key)
        assertTrue(masked.startsWith("sk-or-"))
        assertTrue(masked.endsWith("abcd"))
        assertFalse(masked.contains("example0000"))
        assertEquals("…", KeyRules.mask("short"))
    }
}
