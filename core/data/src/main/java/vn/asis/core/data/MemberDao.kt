package vn.asis.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MemberDao {
    @Query("SELECT * FROM members ORDER BY createdAt ASC, id ASC")
    fun observeAll(): Flow<List<MemberEntity>>

    @Query("SELECT * FROM members ORDER BY createdAt ASC, id ASC")
    suspend fun getAll(): List<MemberEntity>

    @Query("SELECT * FROM members WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): MemberEntity?

    @Insert
    suspend fun insert(entity: MemberEntity): Long

    @Update
    suspend fun update(entity: MemberEntity)

    @Query("DELETE FROM members WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM members")
    suspend fun deleteAll()
}
