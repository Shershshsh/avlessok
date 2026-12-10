package com.example.data

import kotlinx.coroutines.flow.Flow

class SubscriptionRepository(private val subscriptionDao: SubscriptionDao) {
    val allSubscriptions: Flow<List<Subscription>> = subscriptionDao.getAllSubscriptionsFlow()

    suspend fun getAllSubscriptions(): List<Subscription> = subscriptionDao.getAllSubscriptions()

    suspend fun getById(id: Long): Subscription? = subscriptionDao.getSubscriptionById(id)

    suspend fun getByUrl(url: String): Subscription? = subscriptionDao.getSubscriptionByUrl(url)

    suspend fun upsert(subscription: Subscription): Long {
        val existing = subscriptionDao.getSubscriptionByUrl(subscription.url)
        return if (existing != null) {
            val updated = subscription.copy(
                id = existing.id,
                name = subscription.name.ifBlank { existing.name }
            )
            subscriptionDao.updateSubscription(updated)
            existing.id
        } else {
            subscriptionDao.insertSubscription(subscription)
        }
    }

    suspend fun delete(subscription: Subscription) = subscriptionDao.deleteSubscription(subscription)
}
