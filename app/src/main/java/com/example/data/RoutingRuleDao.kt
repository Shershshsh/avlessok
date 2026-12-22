package com.example.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface RoutingRuleDao {
    @Query("SELECT * FROM routing_rules ORDER BY id DESC")
    fun getAllRulesFlow(): Flow<List<RoutingRule>>

    @Query("SELECT * FROM routing_rules ORDER BY id DESC")
    suspend fun getAllRules(): List<RoutingRule>

    @Query("SELECT * FROM routing_rules WHERE type = :type AND value = :value LIMIT 1")
    suspend fun findRule(type: String, value: String): RoutingRule?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRule(rule: RoutingRule): Long

    @Update
    suspend fun updateRule(rule: RoutingRule)

    @Delete
    suspend fun deleteRule(rule: RoutingRule)

    @Query("DELETE FROM routing_rules WHERE id = :id")
    suspend fun deleteRuleById(id: Long)

    @Query("DELETE FROM routing_rules")
    suspend fun clearAllRules()

    @Query("DELETE FROM routing_rules WHERE type != 'PROCESS' OR action != 'PROXY'")
    suspend fun deleteNonProxyAppRules(): Int

    @Transaction
    suspend fun upsertRule(type: String, normalizedValue: String, action: String): UpsertResult {
        val existing = findRule(type, normalizedValue)
        return if (existing == null) {
            insertRule(RoutingRule(type = type, value = normalizedValue, action = action))
            UpsertResult.INSERTED
        } else if (existing.action != action) {
            updateRule(existing.copy(action = action))
            UpsertResult.UPDATED
        } else {
            UpsertResult.UNCHANGED
        }
    }

    enum class UpsertResult {
        INSERTED,
        UPDATED,
        UNCHANGED
    }
}
