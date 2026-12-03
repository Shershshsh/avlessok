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
}
