package vn.asis.core.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "pending_faces")
data class PendingFaceEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val thumbnailJpeg: ByteArray,
    val vector: ByteArray,
    val dim: Int,
    val lightingBucket: String,
    val meanLuma: Float,
    val quality: Float,
    val closestMemberName: String? = null,
    val closestScore: Float = 0f,
    val createdAt: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PendingFaceEntity) return false
        return id == other.id &&
            thumbnailJpeg.contentEquals(other.thumbnailJpeg) &&
            vector.contentEquals(other.vector) &&
            dim == other.dim &&
            lightingBucket == other.lightingBucket &&
            meanLuma == other.meanLuma &&
            quality == other.quality &&
            closestMemberName == other.closestMemberName &&
            closestScore == other.closestScore &&
            createdAt == other.createdAt
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + thumbnailJpeg.contentHashCode()
        result = 31 * result + vector.contentHashCode()
        result = 31 * result + dim
        result = 31 * result + lightingBucket.hashCode()
        result = 31 * result + meanLuma.hashCode()
        result = 31 * result + quality.hashCode()
        result = 31 * result + (closestMemberName?.hashCode() ?: 0)
        result = 31 * result + closestScore.hashCode()
        result = 31 * result + createdAt.hashCode()
        return result
    }
}
