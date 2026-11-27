package vn.asis.core.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "face_embeddings",
    foreignKeys = [
        ForeignKey(
            entity = MemberEntity::class,
            parentColumns = ["id"],
            childColumns = ["memberId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["memberId"])]
)
data class FaceEmbeddingEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val memberId: Long,
    val vector: ByteArray,
    val dim: Int,
    val lightingBucket: String,
    val meanLuma: Float,
    val source: String,
    val quality: Float,
    val createdAt: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FaceEmbeddingEntity) return false
        return id == other.id &&
            memberId == other.memberId &&
            vector.contentEquals(other.vector) &&
            dim == other.dim &&
            lightingBucket == other.lightingBucket &&
            meanLuma == other.meanLuma &&
            source == other.source &&
            quality == other.quality &&
            createdAt == other.createdAt
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + memberId.hashCode()
        result = 31 * result + vector.contentHashCode()
        result = 31 * result + dim
        result = 31 * result + lightingBucket.hashCode()
        result = 31 * result + meanLuma.hashCode()
        result = 31 * result + source.hashCode()
        result = 31 * result + quality.hashCode()
        result = 31 * result + createdAt.hashCode()
        return result
    }
}
