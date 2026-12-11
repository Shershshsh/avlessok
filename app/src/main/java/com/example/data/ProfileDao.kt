package com.example.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {
    @Query("SELECT * FROM vless_profiles ORDER BY id DESC")
    fun getAllProfilesFlow(): Flow<List<VlessProfile>>

    @Query("SELECT * FROM vless_profiles ORDER BY id DESC")
    suspend fun getAllProfiles(): List<VlessProfile>

    @Query("SELECT * FROM vless_profiles WHERE id = :id LIMIT 1")
    suspend fun getProfileById(id: Long): VlessProfile?

    @Query("SELECT * FROM vless_profiles WHERE isSelected = 1 LIMIT 1")
    fun getSelectedProfileFlow(): Flow<VlessProfile?>

    @Query("SELECT * FROM vless_profiles WHERE isSelected = 1 LIMIT 1")
    suspend fun getSelectedProfile(): VlessProfile?

    @Query("SELECT * FROM vless_profiles WHERE subscriptionId = :subscriptionId ORDER BY id DESC")
    suspend fun getProfilesBySubscriptionId(subscriptionId: Long): List<VlessProfile>

    @Query("DELETE FROM vless_profiles WHERE subscriptionId = :subscriptionId")
    suspend fun deleteProfilesBySubscriptionId(subscriptionId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProfile(profile: VlessProfile): Long

    @Update
    suspend fun updateProfile(profile: VlessProfile)

    @Delete
    suspend fun deleteProfile(profile: VlessProfile)

    @Query("UPDATE vless_profiles SET isSelected = 0")
    suspend fun deselectAll()

    @Transaction
    suspend fun selectProfile(id: Long) {
        deselectAll()
        val profile = getProfileById(id)
        if (profile != null) {
            updateProfile(profile.copy(isSelected = true))
        }
    }

    /**
     * Atomically replaces all profiles belonging to [subscriptionId] while preserving
     * selection if the previously selected server still exists in the refreshed subscription.
     */
    @Transaction
    suspend fun replaceSubscriptionProfiles(
        subscriptionId: Long,
        newProfiles: List<VlessProfile>
    ): Long? {
        val currentSelected = getSelectedProfile()
        val wasSelectedFromThisSub = currentSelected?.subscriptionId == subscriptionId
        deleteProfilesBySubscriptionId(subscriptionId)

        var exactMatchedId: Long? = null
        var endpointMatchedId: Long? = null
        var firstInsertedId: Long? = null
        val prevSelected = if (wasSelectedFromThisSub) currentSelected else null
        for (raw in newProfiles) {
            val toInsert = raw.copy(id = 0, subscriptionId = subscriptionId, isSelected = false)
            val newId = insertProfile(toInsert)
            if (firstInsertedId == null) firstInsertedId = newId
            if (prevSelected != null) {
                val sameEndpoint = raw.protocol == prevSelected.protocol &&
                    raw.server.equals(prevSelected.server, ignoreCase = true) &&
                    raw.port == prevSelected.port
                if (sameEndpoint && raw.name == prevSelected.name && exactMatchedId == null) {
                    exactMatchedId = newId
                } else if (sameEndpoint && endpointMatchedId == null) {
                    endpointMatchedId = newId
                }
            }
        }
        val matchedSelectedId = exactMatchedId ?: endpointMatchedId

        val targetSelectedId = when {
            matchedSelectedId != null -> matchedSelectedId
            wasSelectedFromThisSub -> firstInsertedId ?: getAllProfiles().firstOrNull()?.id
            currentSelected == null -> firstInsertedId
            else -> null
        }

        if (targetSelectedId != null) {
            selectProfile(targetSelectedId)
        }
        return targetSelectedId
    }
}
