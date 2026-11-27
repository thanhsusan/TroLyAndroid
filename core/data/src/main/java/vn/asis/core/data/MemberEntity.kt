package vn.asis.core.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "members")
data class MemberEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val honorific: String,
    val assistantPronoun: String,
    val role: String,
    val birthYear: Int? = null,
    val createdAt: Long = System.currentTimeMillis()
)
