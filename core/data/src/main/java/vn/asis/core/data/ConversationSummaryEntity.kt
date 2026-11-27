package vn.asis.core.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "conversation_summaries")
data class ConversationSummaryEntity(
    @PrimaryKey
    val memberId: Long,
    val summary: String,
    val updatedAt: Long = System.currentTimeMillis()
)
