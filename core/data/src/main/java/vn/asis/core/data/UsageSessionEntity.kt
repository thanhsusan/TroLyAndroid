package vn.asis.core.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "usage_sessions",
    indices = [
        Index(value = ["dateEpochDay"]),
        Index(value = ["memberId"])
    ]
)
data class UsageSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val memberId: Long,
    val packageName: String,
    val appLabel: String,
    val dateEpochDay: Long,
    val durationSeconds: Int,
    val updatedAt: Long = System.currentTimeMillis()
)
