package com.myaiphone.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * On-device memory. `vector` holds Needle 3 embeddings (FloatArray → BLOB) when a model
 * is installed; rows without a vector are searched by keyword instead.
 */
@Entity(tableName = "local_memory")
data class LocalMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "text") val text: String,
    @ColumnInfo(name = "kind") val kind: String = "note",
    @ColumnInfo(name = "vector") val vector: ByteArray? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean =
        other is LocalMemoryEntity && other.id == id && other.text == text && other.vector.contentEquals(vector)

    override fun hashCode(): Int = id.hashCode() * 31 + text.hashCode()
}

@Dao
interface LocalMemoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: LocalMemoryEntity): Long

    @Query("SELECT * FROM local_memory ORDER BY created_at DESC LIMIT :limit")
    suspend fun recent(limit: Int = 200): List<LocalMemoryEntity>

    @Query("SELECT * FROM local_memory WHERE id = :id")
    suspend fun byId(id: Long): LocalMemoryEntity?

    @Query("DELETE FROM local_memory WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM local_memory")
    suspend fun clear()

    @Query("SELECT COUNT(*) FROM local_memory")
    suspend fun count(): Int
}
