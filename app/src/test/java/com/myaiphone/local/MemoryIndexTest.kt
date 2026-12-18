package com.myaiphone.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryIndexTest {

    @Test
    fun `identical vectors score one`() {
        val v = floatArrayOf(1f, 2f, 3f)
        assertEquals(1.0, MemoryIndex.cosine(v, v), 0.0001)
    }

    @Test
    fun `orthogonal vectors score zero`() {
        assertEquals(0.0, MemoryIndex.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 0.0001)
    }

    @Test
    fun `mismatched or empty vectors score zero`() {
        assertEquals(0.0, MemoryIndex.cosine(floatArrayOf(1f), floatArrayOf(1f, 2f)), 0.0001)
        assertEquals(0.0, MemoryIndex.cosine(floatArrayOf(), floatArrayOf()), 0.0001)
    }

    @Test
    fun `semantic search ranks the closest memory first`() {
        val entries = listOf(
            MemoryIndex.Entry(1, "the garage code is 4411", floatArrayOf(1f, 0f, 0f)),
            MemoryIndex.Entry(2, "my sister lives in Addis", floatArrayOf(0f, 1f, 0f))
        )
        val hits = MemoryIndex.search(entries, "garage code", floatArrayOf(0.9f, 0.1f, 0f))
        assertEquals(1L, hits.first().entry.id)
        assertTrue(hits.first().semantic)
    }

    @Test
    fun `without vectors the search is keyword based and says so`() {
        val entries = listOf(
            MemoryIndex.Entry(1, "buy milk and bread", null),
            MemoryIndex.Entry(2, "call the dentist", null)
        )
        val hits = MemoryIndex.search(entries, "dentist appointment", null)
        assertEquals(2L, hits.first().entry.id)
        assertFalse(hits.first().semantic)
    }

    @Test
    fun `vectors survive a byte round trip`() {
        val v = floatArrayOf(0.25f, -1.5f, 3.75f)
        val restored = MemoryIndex.fromBytes(MemoryIndex.toBytes(v))!!
        assertEquals(v.size, restored.size)
        assertTrue(v.contentEquals(restored))
    }

    @Test
    fun `empty query returns nothing`() {
        assertTrue(MemoryIndex.search(listOf(MemoryIndex.Entry(1, "x", null)), "   ", null).isEmpty())
    }
}
