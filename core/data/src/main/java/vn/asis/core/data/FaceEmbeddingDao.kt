package vn.asis.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class MemberCount(
    val memberId: Long,
    val cnt: Int
)

@Dao
interface FaceEmbeddingDao {
    @Query("SELECT * FROM face_embeddings")
    fun observeAll(): Flow<List<FaceEmbeddingEntity>>

    @Query("SELECT * FROM face_embeddings")
    suspend fun getAll(): List<FaceEmbeddingEntity>

    @Query("SELECT * FROM face_embeddings WHERE memberId = :memberId ORDER BY createdAt ASC, id ASC")
    suspend fun byMember(memberId: Long): List<FaceEmbeddingEntity>

    @Query("SELECT * FROM face_embeddings WHERE memberId = :memberId AND lightingBucket = :bucket ORDER BY createdAt ASC, id ASC")
    suspend fun byMemberAndBucket(memberId: Long, bucket: String): List<FaceEmbeddingEntity>

    @Insert
    suspend fun insert(entity: FaceEmbeddingEntity): Long

    @Query("DELETE FROM face_embeddings WHERE memberId = :memberId")
    suspend fun deleteByMember(memberId: Long)

    @Query("DELETE FROM face_embeddings WHERE memberId = :memberId AND source = 'AUTO'")
    suspend fun deleteAutoByMember(memberId: Long)

    @Query("DELETE FROM face_embeddings WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT memberId, COUNT(*) AS cnt FROM face_embeddings GROUP BY memberId")
    suspend fun countsByMember(): List<MemberCount>

    @Query("SELECT memberId, COUNT(*) AS cnt FROM face_embeddings GROUP BY memberId")
    fun observeCountsByMember(): Flow<List<MemberCount>>

    @Query("SELECT COUNT(*) FROM face_embeddings")
    suspend fun countAll(): Int

    @Query("DELETE FROM face_embeddings")
    suspend fun deleteAll()
}
