package vn.asis.core.data

import androidx.room.withTransaction

class MemberRepository(
    private val db: AsisDatabase
) {
    private val memberDao: MemberDao get() = db.memberDao()
    private val faceEmbeddingDao: FaceEmbeddingDao get() = db.faceEmbeddingDao()
    private val memoryDao: MemoryDao get() = db.memoryDao()
    private val chatDao: ChatDao get() = db.chatDao()
    private val pendingFaceDao: PendingFaceDao get() = db.pendingFaceDao()
    private val usageSessionDao: UsageSessionDao get() = db.usageSessionDao()

    suspend fun deleteMemberCompletely(memberId: Long) {
        db.withTransaction {
            faceEmbeddingDao.deleteByMember(memberId)
            memoryDao.deleteByMember(memberId)
            chatDao.deleteByMember(memberId)
            usageSessionDao.deleteByMember(memberId)
            memberDao.delete(memberId)
        }
    }

    suspend fun deleteAllMembersData() {
        db.withTransaction {
            faceEmbeddingDao.deleteAll()
            pendingFaceDao.deleteAll()
            memoryDao.deleteAll()
            chatDao.clear()
            usageSessionDao.deleteAll()
            memberDao.deleteAll()
        }
    }
}
