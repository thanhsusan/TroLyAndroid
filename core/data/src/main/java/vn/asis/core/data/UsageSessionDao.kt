package vn.asis.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction

data class DailyUsageTotal(
    val dateEpochDay: Long,
    val totalSeconds: Int
)

data class AppUsageTotal(
    val packageName: String,
    val appLabel: String,
    val totalSeconds: Int
)

@Dao
interface UsageSessionDao {
    @Query("SELECT * FROM usage_sessions WHERE dateEpochDay = :day AND memberId = :memberId AND packageName = :pkg LIMIT 1")
    suspend fun findRow(day: Long, memberId: Long, pkg: String): UsageSessionEntity?

    @Insert
    suspend fun insert(entity: UsageSessionEntity): Long

    @Query("UPDATE usage_sessions SET durationSeconds = durationSeconds + :deltaSec, appLabel = :label, updatedAt = :now WHERE id = :id")
    suspend fun addDuration(id: Long, deltaSec: Int, label: String, now: Long)

    @Transaction
    suspend fun recordUsage(day: Long, memberId: Long, pkg: String, label: String, deltaSec: Int) {
        if (deltaSec <= 0) return
        val now = System.currentTimeMillis()
        val existing = findRow(day, memberId, pkg)
        if (existing != null) {
            addDuration(existing.id, deltaSec, label, now)
        } else {
            insert(
                UsageSessionEntity(
                    memberId = memberId,
                    packageName = pkg,
                    appLabel = label,
                    dateEpochDay = day,
                    durationSeconds = deltaSec,
                    updatedAt = now
                )
            )
        }
    }

    @Query(
        "SELECT dateEpochDay, SUM(durationSeconds) AS totalSeconds " +
            "FROM usage_sessions WHERE dateEpochDay >= :sinceDay " +
            "GROUP BY dateEpochDay ORDER BY dateEpochDay DESC"
    )
    suspend fun dailyTotalsSince(sinceDay: Long): List<DailyUsageTotal>

    @Query(
        "SELECT packageName, MAX(appLabel) AS appLabel, SUM(durationSeconds) AS totalSeconds " +
            "FROM usage_sessions WHERE dateEpochDay >= :sinceDay " +
            "GROUP BY packageName ORDER BY totalSeconds DESC LIMIT :limit"
    )
    suspend fun topAppsSince(sinceDay: Long, limit: Int): List<AppUsageTotal>

    @Query(
        "SELECT * FROM usage_sessions WHERE dateEpochDay >= :sinceDay " +
            "ORDER BY dateEpochDay DESC, durationSeconds DESC"
    )
    suspend fun sessionsSince(sinceDay: Long): List<UsageSessionEntity>

    @Query("DELETE FROM usage_sessions WHERE dateEpochDay < :cutoffDay")
    suspend fun deleteOlderThan(cutoffDay: Long)

    @Query("DELETE FROM usage_sessions WHERE memberId = :memberId")
    suspend fun deleteByMember(memberId: Long)

    @Query("DELETE FROM usage_sessions")
    suspend fun deleteAll()
}
