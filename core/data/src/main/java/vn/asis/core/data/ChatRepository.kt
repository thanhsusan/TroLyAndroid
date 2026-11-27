package vn.asis.core.data

import vn.asis.core.common.ChatTurn

class ChatRepository(private val chatDao: ChatDao) {

    suspend fun recentTurns(memberId: Long = 0L, limit: Int = 20): List<ChatTurn> {
        return chatDao.recent(memberId, limit)
            .asReversed()
            .map { entity ->
                val role = if (entity.role == ChatTurn.Role.MODEL.name) {
                    ChatTurn.Role.MODEL
                } else {
                    ChatTurn.Role.USER
                }
                ChatTurn(role = role, text = entity.text)
            }
    }

    suspend fun append(memberId: Long = 0L, role: ChatTurn.Role, text: String) {
        chatDao.insert(
            ChatMessageEntity(
                memberId = memberId,
                role = role.name,
                text = text,
                ts = System.currentTimeMillis()
            )
        )
        chatDao.trim(200)
    }

    suspend fun clear() {
        chatDao.clear()
    }
}
