package vn.asis.core.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "memory_notes",
    indices = [Index(value = ["memberId"])]
)
data class MemoryNoteEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val memberId: Long,
    val category: String,
    val content: String,
    val updatedAt: Long = System.currentTimeMillis()
)
