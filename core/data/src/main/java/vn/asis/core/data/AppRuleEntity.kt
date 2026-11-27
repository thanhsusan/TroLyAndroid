package vn.asis.core.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "app_rules")
data class AppRuleEntity(
    @PrimaryKey
    val packageName: String,
    val appLabel: String,
    val controlled: Boolean,
    val dailyLimitMin: Int = 0
)
