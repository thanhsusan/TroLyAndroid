package vn.asis.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AppRuleDao {
    @Query("SELECT * FROM app_rules ORDER BY appLabel ASC")
    fun observeAll(): Flow<List<AppRuleEntity>>

    @Query("SELECT packageName FROM app_rules WHERE controlled = 1")
    fun observeControlledPackages(): Flow<List<String>>

    @Query("SELECT packageName FROM app_rules WHERE controlled = 1")
    suspend fun getControlledPackages(): List<String>

    @Query("SELECT * FROM app_rules WHERE controlled = 1")
    suspend fun getControlledRules(): List<AppRuleEntity>

    @Query("SELECT * FROM app_rules WHERE packageName = :pkg LIMIT 1")
    suspend fun getRule(pkg: String): AppRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: AppRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<AppRuleEntity>)

    @Query("DELETE FROM app_rules")
    suspend fun clearAll()
}
