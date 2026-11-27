package vn.asis.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_notes WHERE memberId = :memberId ORDER BY updatedAt DESC, id DESC LIMIT :limit")
    suspend fun notes(memberId: Long, limit: Int): List<MemoryNoteEntity>

    @Insert
    suspend fun insertNote(entity: MemoryNoteEntity): Long

    @Query(
        "DELETE FROM memory_notes WHERE memberId = :memberId AND id NOT IN " +
            "(SELECT id FROM memory_notes WHERE memberId = :memberId ORDER BY updatedAt DESC, id DESC LIMIT :keep)"
    )
    suspend fun deleteOldNotes(memberId: Long, keep: Int)

    @Query("SELECT * FROM conversation_summaries WHERE memberId = :memberId LIMIT 1")
    suspend fun summary(memberId: Long): ConversationSummaryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSummary(entity: ConversationSummaryEntity)

    @Query("DELETE FROM memory_notes WHERE memberId = :memberId")
    suspend fun deleteNotesByMember(memberId: Long)

    @Query("DELETE FROM conversation_summaries WHERE memberId = :memberId")
    suspend fun deleteSummaryByMember(memberId: Long)

    @Transaction
    suspend fun deleteByMember(memberId: Long) {
        deleteNotesByMember(memberId)
        deleteSummaryByMember(memberId)
    }

    @Query("DELETE FROM memory_notes")
    suspend fun deleteAllNotes()

    @Query("DELETE FROM conversation_summaries")
    suspend fun deleteAllSummaries()

    @Transaction
    suspend fun deleteAll() {
        deleteAllNotes()
        deleteAllSummaries()
    }
}
