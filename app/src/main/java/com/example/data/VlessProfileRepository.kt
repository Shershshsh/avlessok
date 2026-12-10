package com.example.data

import kotlinx.coroutines.flow.Flow

class VlessProfileRepository(private val profileDao: ProfileDao) {
    val allProfiles: Flow<List<VlessProfile>> = profileDao.getAllProfilesFlow()
    val selectedProfile: Flow<VlessProfile?> = profileDao.getSelectedProfileFlow()

    suspend fun getAllProfiles(): List<VlessProfile> {
        return profileDao.getAllProfiles()
    }

    suspend fun getProfileById(id: Long): VlessProfile? {
        return profileDao.getProfileById(id)
    }

    suspend fun getSelectedProfile(): VlessProfile? {
        return profileDao.getSelectedProfile()
    }

    suspend fun insert(profile: VlessProfile): Long {
        return profileDao.insertProfile(profile)
    }

    suspend fun update(profile: VlessProfile) {
        profileDao.updateProfile(profile)
    }

    suspend fun delete(profile: VlessProfile) {
        profileDao.deleteProfile(profile)
    }

    suspend fun selectProfile(id: Long) {
        profileDao.selectProfile(id)
    }

    suspend fun replaceSubscriptionProfiles(subscriptionId: Long, profiles: List<VlessProfile>): Long? {
        return profileDao.replaceSubscriptionProfiles(subscriptionId, profiles)
    }

    suspend fun deleteBySubscriptionId(subscriptionId: Long) {
        profileDao.deleteProfilesBySubscriptionId(subscriptionId)
    }
}
