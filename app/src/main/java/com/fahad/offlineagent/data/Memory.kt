package com.fahad.offlineagent.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Compact cross-chat memory: short excerpts of what the user told the assistant
 * in earlier conversations. Kept in its own table so starting a new chat, model
 * reloads or app restarts never erase what the assistant has learned about the
 * user. Retrieval is keyword + recency based (fully on-device, no embeddings).
 */
@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAt: Long,
)

@Dao
interface MemoryDao {
    @Insert
    fun insert(memory: MemoryEntity): Long

    @Query("SELECT COUNT(*) FROM memories WHERE text = :text")
    fun countText(text: String): Int

    @Query("SELECT * FROM memories ORDER BY createdAt DESC LIMIT :limit")
    fun recent(limit: Int): List<MemoryEntity>

    @Query("DELETE FROM memories WHERE id NOT IN (SELECT id FROM memories ORDER BY createdAt DESC LIMIT :keep)")
    fun trimTo(keep: Int)

    @Query("SELECT COUNT(*) FROM memories")
    fun count(): Int

    @Query("DELETE FROM memories")
    fun clear()
}
