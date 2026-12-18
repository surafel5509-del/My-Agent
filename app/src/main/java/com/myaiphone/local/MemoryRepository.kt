package com.myaiphone.local

import com.myaiphone.data.local.LocalMemoryDao
import com.myaiphone.data.local.LocalMemoryEntity

/**
 * Persistent local memory with two search modes, and no silent substitution:
 * semantic (Needle 3 embeddings) when a vector exists for the query, keyword otherwise.
 */
class MemoryRepository(private val dao: LocalMemoryDao) {

    suspend fun remember(text: String, kind: String = "note", vector: FloatArray? = null): Long =
        dao.insert(
            LocalMemoryEntity(
                text = text.take(4000),
                kind = kind,
                vector = vector?.let { MemoryIndex.toBytes(it) }
            )
        )

    suspend fun count(): Int = dao.count()

    suspend fun forget(id: Long) = dao.delete(id)

    suspend fun clear() = dao.clear()

    suspend fun search(query: String, queryVector: FloatArray?, topK: Int = 5): List<MemoryIndex.Hit> {
        val rows = dao.recent()
        val entries = rows.map {
            MemoryIndex.Entry(
                id = it.id,
                text = it.text,
                vector = MemoryIndex.fromBytes(it.vector),
                createdAt = it.createdAt
            )
        }
        return MemoryIndex.search(entries, query, queryVector, topK)
    }

    suspend fun recent(limit: Int = 20): List<LocalMemoryEntity> = dao.recent(limit)
}
