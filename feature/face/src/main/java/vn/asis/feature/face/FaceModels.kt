package vn.asis.feature.face

enum class LightingBucket {
    DARK,
    NORMAL,
    BRIGHT;

    companion object {
        fun fromLuma(meanLuma: Float): LightingBucket = when {
            meanLuma < 70f -> DARK
            meanLuma > 170f -> BRIGHT
            else -> NORMAL
        }
    }
}

data class FaceSample(
    val embedding: FloatArray,
    val meanLuma: Float,
    val quality: Float,
    val eulerY: Float,
    val eulerZ: Float,
    val faceFound: Boolean = true,
    val thumbnailJpeg: ByteArray = ByteArray(0)
) {
    val lightingBucket: LightingBucket
        get() = LightingBucket.fromLuma(meanLuma)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FaceSample) return false
        return embedding.contentEquals(other.embedding) &&
            meanLuma == other.meanLuma &&
            quality == other.quality &&
            eulerY == other.eulerY &&
            eulerZ == other.eulerZ &&
            faceFound == other.faceFound &&
            thumbnailJpeg.contentEquals(other.thumbnailJpeg)
    }

    override fun hashCode(): Int {
        var result = embedding.contentHashCode()
        result = 31 * result + meanLuma.hashCode()
        result = 31 * result + quality.hashCode()
        result = 31 * result + eulerY.hashCode()
        result = 31 * result + eulerZ.hashCode()
        result = 31 * result + faceFound.hashCode()
        result = 31 * result + thumbnailJpeg.contentHashCode()
        return result
    }
}

data class MatchResult(
    val memberId: Long?,
    val top1: Float,
    val top2: Float,
    val top1MemberId: Long?
)
