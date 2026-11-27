package vn.asis.core.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val memberId: Long = 0L,
    val role: String,
    val text: String,
    val ts: Long
)
