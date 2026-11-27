package vn.asis.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface ChatDao {
    @Insert
    suspend fun insert(entity: ChatMessageEntity)

    @Query("SELECT * FROM chat_messages WHERE memberId = :memberId ORDER BY ts DESC, id DESC LIMIT :limit")
    suspend fun recent(memberId: Long, limit: Int): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE memberId = :memberId AND ts > :ts ORDER BY ts ASC, id ASC")
    suspend fun since(memberId: Long, ts: Long): List<ChatMessageEntity>

    @Query("DELETE FROM chat_messages WHERE memberId = :memberId")
    suspend fun deleteByMember(memberId: Long)

    @Query("DELETE FROM chat_messages WHERE id NOT IN (SELECT id FROM chat_messages ORDER BY ts DESC, id DESC LIMIT :keep)")
    suspend fun trim(keep: Int)

    @Query("DELETE FROM chat_messages")
    suspend fun clear()
}
