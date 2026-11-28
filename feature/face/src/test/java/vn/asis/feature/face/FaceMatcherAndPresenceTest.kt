package vn.asis.feature.face

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.asis.core.data.FaceEmbeddingDao
import vn.asis.core.data.FaceEmbeddingEntity
import vn.asis.core.data.MemberCount

class FaceMatcherAndPresenceTest {

    private class FakeEmbeddingDao(
        private val items: MutableList<FaceEmbeddingEntity> = mutableListOf()
    ) : FaceEmbeddingDao {
        override fun observeAll(): Flow<List<FaceEmbeddingEntity>> = flowOf(items.toList())
        override suspend fun getAll(): List<FaceEmbeddingEntity> = items.toList()
        override suspend fun byMember(memberId: Long): List<FaceEmbeddingEntity> = items.filter { it.memberId == memberId }
        override suspend fun byMemberAndBucket(memberId: Long, bucket: String): List<FaceEmbeddingEntity> =
            items.filter { it.memberId == memberId && it.lightingBucket == bucket }
        override suspend fun insert(entity: FaceEmbeddingEntity): Long {
            items.add(entity)
            return entity.id
        }
        override suspend fun deleteByMember(memberId: Long) {
            items.removeAll { it.memberId == memberId }
        }
        override suspend fun deleteAutoByMember(memberId: Long) {
            items.removeAll { it.memberId == memberId && it.source == "AUTO" }
        }
        override suspend fun deleteById(id: Long) {
            items.removeAll { it.id == id }
        }
        override suspend fun countsByMember(): List<MemberCount> = emptyList()
        override fun observeCountsByMember(): Flow<List<MemberCount>> = flowOf(emptyList())
        override suspend fun countAll(): Int = items.size
        override suspend fun deleteAll() = items.clear()
    }

    @Test
    fun faceMatcherAcceptsClearWinnerAndRejectsAmbiguousMatch() = runTest {
        val dao = FakeEmbeddingDao(
            mutableListOf(
                FaceEmbeddingEntity(
                    id = 1L,
                    memberId = 10L,
                    vector = FacePipeline.floatArrayToBytes(floatArrayOf(1f, 0f, 0f, 0f)),
                    dim = 4,
                    lightingBucket = "NORMAL",
                    meanLuma = 120f,
                    source = "ENROLL",
                    quality = 0.4f
                ),
                FaceEmbeddingEntity(
                    id = 2L,
                    memberId = 20L,
                    vector = FacePipeline.floatArrayToBytes(floatArrayOf(0f, 1f, 0f, 0f)),
                    dim = 4,
                    lightingBucket = "NORMAL",
                    meanLuma = 120f,
                    source = "ENROLL",
                    quality = 0.4f
                )
            )
        )
        val matcher = FaceMatcher(dao)

        val clearHit = matcher.match(floatArrayOf(0.95f, 0.31f, 0f, 0f))
        assertEquals(10L, clearHit.memberId)

        // Almost equal similarity between member 10 and member 20 -> margin < 0.08 -> rejected
        val ambiguous = matcher.match(floatArrayOf(0.71f, 0.70f, 0f, 0f))
        assertNull(ambiguous.memberId)
    }

    @Test
    fun presenceTrackerHoldsWithinWindowAndExpiresAfter10Minutes() {
        val tracker = PresenceTracker()
        val t0 = 1_000_000L
        tracker.onRecognized(7L, nowMs = t0)
        assertEquals(7L, tracker.activeMemberId(nowMs = t0 + 5 * 60_000L))

        tracker.onUnknown(nowMs = t0 + PresenceTracker.HOLD_DURATION_MS + 1L)
        assertNull(tracker.activeMemberId(nowMs = t0 + PresenceTracker.HOLD_DURATION_MS + 1L))
    }
}
