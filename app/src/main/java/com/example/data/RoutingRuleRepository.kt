package com.example.data

import kotlinx.coroutines.flow.Flow

class RoutingRuleRepository(private val routingRuleDao: RoutingRuleDao) {
    val allRules: Flow<List<RoutingRule>> = routingRuleDao.getAllRulesFlow()

    suspend fun getAllRules(): List<RoutingRule> = routingRuleDao.getAllRules()

    suspend fun insertRuleWithNormalization(
        type: String,
        rawValue: String,
        action: String
    ): RoutingRuleDao.UpsertResult? {
        if (rawValue.isBlank()) return null

        val normalizedValue = RoutingRule.normalize(type, rawValue)
        if (normalizedValue.isEmpty()) return null

        return routingRuleDao.upsertRule(type, normalizedValue, action)
    }

    suspend fun upsertAppRule(packageName: String, action: String): RoutingRuleDao.UpsertResult {
        val normalizedValue = RoutingRule.normalize(RoutingRule.TYPE_PROCESS, packageName)
        return routingRuleDao.upsertRule(RoutingRule.TYPE_PROCESS, normalizedValue, action)
    }

    suspend fun deleteRule(rule: RoutingRule) {
        routingRuleDao.deleteRule(rule)
    }

    suspend fun deleteRuleById(id: Long) {
        routingRuleDao.deleteRuleById(id)
    }

    suspend fun clearRules() {
        routingRuleDao.clearAllRules()
    }

    suspend fun cleanupLegacyNonAppRules(): Int {
        return routingRuleDao.deleteNonProxyAppRules()
    }
}
