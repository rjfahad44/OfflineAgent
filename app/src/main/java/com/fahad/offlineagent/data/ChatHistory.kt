package com.fahad.offlineagent.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Chat history persisted on-device. The LiteRT-LM conversation holds the model
 * context for the live session; these rows are what the user can reopen after an
 * app restart. DAO functions are blocking on purpose (see NoteDao comment).
 */
@Entity(tableName = "threads")
data class ThreadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "messages",
    indices = [Index(value = ["threadId"], name = "index_messages_threadId")],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val threadId: Long,
    val role: String, // "user" | "agent"
    val text: String,
    val createdAt: Long,
    /** Optional image the user attached to this message (absolute file path). */
    val imagePath: String? = null,
    /** Reasoning streamed before the visible answer; kept separate so it can be collapsed. */
    @ColumnInfo(defaultValue = "''") val thinking: String = "",
    /** Token usage / speed statistics of an assistant reply. */
    @ColumnInfo(defaultValue = "0") val inputTokens: Int = 0,
    @ColumnInfo(defaultValue = "0") val outputTokens: Int = 0,
    @ColumnInfo(defaultValue = "0") val durationMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val tokensPerSec: Float = 0f,
)

@Dao
interface HistoryDao {

    @Insert
    fun insertThread(thread: ThreadEntity): Long

    @Insert
    fun insertMessage(message: MessageEntity): Long

    @Query("SELECT * FROM threads ORDER BY updatedAt DESC")
    fun listThreads(): List<ThreadEntity>

    @Query("SELECT * FROM messages WHERE threadId = :threadId ORDER BY createdAt ASC, id ASC")
    fun messagesFor(threadId: Long): List<MessageEntity>

    @Query("UPDATE threads SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    fun touchThread(id: Long, title: String, updatedAt: Long)

    @Query("UPDATE threads SET updatedAt = :updatedAt WHERE id = :id")
    fun touchThreadTime(id: Long, updatedAt: Long)

    @Query("UPDATE messages SET text = :text WHERE id = :id")
    fun updateMessageText(id: Long, text: String)

    @Query("DELETE FROM messages WHERE threadId = :threadId AND id > :id")
    fun deleteMessagesAfter(threadId: Long, id: Long)

    @Query("DELETE FROM messages WHERE id = :id")
    fun deleteMessage(id: Long)

    @Query("DELETE FROM threads WHERE id = :id")
    fun deleteThread(id: Long)

    @Query("DELETE FROM messages WHERE threadId = :id")
    fun deleteMessagesFor(id: Long)

    @Query("DELETE FROM messages")
    fun clearMessages()

    @Query("DELETE FROM threads")
    fun clearThreads()
}
