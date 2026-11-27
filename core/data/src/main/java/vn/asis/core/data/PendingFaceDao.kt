package vn.asis.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingFaceDao {
    @Query("SELECT * FROM pending_faces ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<PendingFaceEntity>>

    @Query("SELECT * FROM pending_faces ORDER BY createdAt DESC, id DESC")
    suspend fun getAll(): List<PendingFaceEntity>

    @Insert
    suspend fun insert(entity: PendingFaceEntity): Long

    @Query("DELETE FROM pending_faces WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM pending_faces")
    suspend fun deleteAll()

    @Query(
        "DELETE FROM pending_faces WHERE id NOT IN " +
            "(SELECT id FROM pending_faces ORDER BY createdAt DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimOldest(keep: Int)
}
