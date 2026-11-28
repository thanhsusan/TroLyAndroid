package vn.asis.assistant

import kotlinx.coroutines.flow.first
import vn.asis.core.common.AppMode
import vn.asis.core.common.MemberProfile
import vn.asis.core.data.FaceEmbeddingDao
import vn.asis.core.data.MemberDao
import vn.asis.core.data.SettingsRepository
import vn.asis.feature.face.PresenceTracker

class ProfileResolver(
    private val settings: SettingsRepository,
    private val memberDao: MemberDao,
    private val embeddingDao: FaceEmbeddingDao,
    private val presenceTracker: PresenceTracker
) {

    suspend fun currentProfile(): MemberProfile {
        val activeId = presenceTracker.activeMemberId()
        if (activeId != null) {
            val member = memberDao.getById(activeId)
            if (member != null) {
                val mode = if (member.role == AppMode.CHILD.name) AppMode.CHILD else AppMode.ADULT
                return MemberProfile(
                    id = member.id,
                    name = member.name,
                    honorific = member.honorific,
                    assistantSelfPronoun = member.assistantPronoun,
                    mode = mode
                )
            }
        }

        val recognitionEnabled = settings.faceRecognitionEnabled.first()
        if (recognitionEnabled && embeddingDao.countAll() > 0) {
            val strictChild = settings.strictChildFallbackEnabled.first()
            val hasChildMember = memberDao.getAll().any { it.role == AppMode.CHILD.name }
            if (strictChild && (hasChildMember || settings.testMode.first() == AppMode.CHILD)) {
                return MemberProfile(
                    id = -1L,
                    name = "Khách (An toàn Trẻ em)",
                    honorific = "bạn",
                    assistantSelfPronoun = "mình",
                    mode = AppMode.CHILD
                )
            }
            return MemberProfile(
                id = -1L,
                name = "Khách",
                honorific = "bạn",
                assistantSelfPronoun = "mình",
                mode = AppMode.GUEST
            )
        }

        return settings.currentProfile()
    }
}
