package com.myaiphone.local

import java.nio.ByteBuffer
import kotlin.math.sqrt

/**
 * Local semantic memory. Vectors come from Needle 3 (`cactus_embed`); when the model is
 * not installed the repository falls back to keyword scoring and says so, instead of
 * pretending a semantic search happened.
 */
object MemoryIndex {

    data class Entry(val id: Long, val text: String, val vector: FloatArray?, val createdAt: Long = 0L)

    data class Hit(val entry: Entry, val score: Double, val semantic: Boolean)

    fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        if (na == 0.0 || nb == 0.0) return 0.0
        return dot / (sqrt(na) * sqrt(nb))
    }

    fun search(entries: List<Entry>, query: String, queryVector: FloatArray?, topK: Int = 5): List<Hit> {
        if (entries.isEmpty()) return emptyList()
        val scored = if (queryVector != null && entries.any { it.vector != null }) {
            entries.map { entry ->
                val vector = entry.vector
                Hit(entry, if (vector != null) cosine(queryVector, vector) else 0.0, semantic = vector != null)
            }
        } else {
            keywordScore(entries, query)
        }
        return scored
            .filter { it.score > 0.0 || it.semantic }
            .sortedByDescending { it.score }
            .take(topK.coerceIn(1, 50))
    }

    /** Deterministic fallback: term overlap with a length penalty. */
    fun keywordScore(entries: List<Entry>, query: String): List<Hit> {
        val terms = tokens(query)
        if (terms.isEmpty()) return emptyList()
        return entries.map { entry ->
            val entryTerms = tokens(entry.text)
            val overlap = terms.count { it in entryTerms }
            Hit(entry, overlap.toDouble() / terms.size, semantic = false)
        }
    }

    fun tokens(text: String): Set<String> =
        text.lowercase()
            .split(Regex("[^a-z0-9\\u1200-\\u137F]+"))
            .filter { it.length > 1 }
            .toSet()

    fun toBytes(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * 4)
        vector.forEach { buffer.putFloat(it) }
        return buffer.array()
    }

    fun fromBytes(bytes: ByteArray?): FloatArray? {
        if (bytes == null || bytes.size % 4 != 0) return null
        val buffer = ByteBuffer.wrap(bytes)
        val vector = FloatArray(bytes.size / 4)
        for (i in vector.indices) vector[i] = buffer.float
        return vector
    }
}
