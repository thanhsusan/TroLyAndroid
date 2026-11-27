package vn.asis.feature.face

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import vn.asis.core.data.FaceEmbeddingDao
import kotlin.math.sqrt

class FaceMatcher(
    private val embeddingDao: FaceEmbeddingDao
) {
    private data class CachedEntry(
        val memberId: Long,
        val vector: FloatArray
    )

    private val cacheMutex = Mutex()

    @Volatile
    private var cache: List<CachedEntry>? = null

    fun invalidate() {
        cache = null
    }

    suspend fun match(embedding: FloatArray): MatchResult {
        val entries = getEntries()
        if (entries.isEmpty()) {
            return MatchResult(memberId = null, top1 = 0f, top2 = 0f, top1MemberId = null)
        }

        val scoresByMember = HashMap<Long, Float>()
        for (entry in entries) {
            if (entry.vector.size != embedding.size) continue
            val sim = cosineSimilarity(embedding, entry.vector)
            val prev = scoresByMember[entry.memberId]
            if (prev == null || sim > prev) {
                scoresByMember[entry.memberId] = sim
            }
        }

        if (scoresByMember.isEmpty()) {
            return MatchResult(memberId = null, top1 = 0f, top2 = 0f, top1MemberId = null)
        }

        val sorted = scoresByMember.entries.sortedByDescending { it.value }
        val top1Entry = sorted[0]
        val top1 = top1Entry.value
        val top2 = if (sorted.size > 1) sorted[1].value else 0f

        val accepted = top1 >= T_ACCEPT && (top1 - top2) >= MARGIN
        return MatchResult(
            memberId = if (accepted) top1Entry.key else null,
            top1 = top1,
            top2 = top2,
            top1MemberId = top1Entry.key
        )
    }

    private suspend fun getEntries(): List<CachedEntry> {
        cache?.let { return it }
        return cacheMutex.withLock {
            cache?.let { return@withLock it }
            val loaded = embeddingDao.getAll().map { entity ->
                CachedEntry(
                    memberId = entity.memberId,
                    vector = FacePipeline.bytesToFloatArray(entity.vector)
                )
            }
            cache = loaded
            loaded
        }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float = cosineSimilarity(a, b)

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-8) (dot / denom).toFloat() else 0f
    }

    companion object {
        const val T_ACCEPT = 0.65f
        const val MARGIN = 0.08f
        const val T_HIGH = 0.78f
        const val MARGIN_HIGH = 0.15f
        const val DUPLICATE_COSINE_THRESHOLD = 0.95f
        const val MAX_AUTO_PER_BUCKET = 4
    }
}
