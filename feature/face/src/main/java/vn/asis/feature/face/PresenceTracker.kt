package vn.asis.feature.face

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Presence(
    val memberId: Long?,
    val lastSeenAt: Long
)

class PresenceTracker {

    private val _presence = MutableStateFlow(Presence(memberId = null, lastSeenAt = 0L))
    val presence: StateFlow<Presence> = _presence.asStateFlow()

    fun onRecognized(memberId: Long, nowMs: Long = System.currentTimeMillis()) {
        _presence.value = Presence(memberId = memberId, lastSeenAt = nowMs)
    }

    fun onUnknown(nowMs: Long = System.currentTimeMillis()) {
        val current = _presence.value
        if (current.memberId != null && (nowMs - current.lastSeenAt) > HOLD_DURATION_MS) {
            _presence.value = Presence(memberId = null, lastSeenAt = 0L)
        }
    }

    fun activeMemberId(nowMs: Long = System.currentTimeMillis()): Long? {
        val current = _presence.value
        val id = current.memberId ?: return null
        return if ((nowMs - current.lastSeenAt) <= HOLD_DURATION_MS) {
            id
        } else {
            _presence.value = Presence(memberId = null, lastSeenAt = 0L)
            null
        }
    }

    fun clear() {
        _presence.value = Presence(memberId = null, lastSeenAt = 0L)
    }

    companion object {
        const val HOLD_DURATION_MS = 10 * 60 * 1000L
    }
}
