package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

// IMMUTABLE INVARIANT: Do NOT rename "vless_settings" or existing keys;
// doing so breaks seamless in-place upgrades and drops user preferences.
private val Context.vlessDataStore: DataStore<Preferences> by preferencesDataStore(name = "vless_settings")

data class VpnSettings(
    val routingMode: String = "RULE",
    val autoConnectOnBoot: Boolean = false,
    val wasVpnActive: Boolean = false,
    val lastKnownVersionCode: Int = 0,
    val lastUpdateCheckMs: Long = 0L,
    val dismissedUpdateTag: String = ""
)

class VlessPreferencesRepository(private val context: Context) {

    private object Keys {
        val ROUTING_MODE = stringPreferencesKey("routing_mode")
        val AUTO_CONNECT_ON_BOOT = booleanPreferencesKey("auto_connect_on_boot")
        val WAS_VPN_ACTIVE = booleanPreferencesKey("was_vpn_active")
        val LAST_KNOWN_VERSION_CODE = intPreferencesKey("last_known_version_code")
        val LAST_UPDATE_CHECK_MS = longPreferencesKey("last_update_check_ms")
        val DISMISSED_UPDATE_TAG = stringPreferencesKey("dismissed_update_tag")
    }

    val settingsFlow: Flow<VpnSettings> = context.vlessDataStore.data.map { prefs ->
        VpnSettings(
            routingMode = prefs[Keys.ROUTING_MODE] ?: "RULE",
            autoConnectOnBoot = prefs[Keys.AUTO_CONNECT_ON_BOOT] ?: false,
            wasVpnActive = prefs[Keys.WAS_VPN_ACTIVE] ?: false,
            lastKnownVersionCode = prefs[Keys.LAST_KNOWN_VERSION_CODE] ?: 0,
            lastUpdateCheckMs = prefs[Keys.LAST_UPDATE_CHECK_MS] ?: 0L,
            dismissedUpdateTag = prefs[Keys.DISMISSED_UPDATE_TAG] ?: ""
        )
    }

    suspend fun setRoutingMode(mode: String) {
        val normalized = if (mode.equals("GLOBAL", ignoreCase = true)) "GLOBAL" else "RULE"
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.ROUTING_MODE] = normalized
        }
    }

    suspend fun setAutoConnectOnBoot(enabled: Boolean) {
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.AUTO_CONNECT_ON_BOOT] = enabled
        }
    }

    suspend fun setWasVpnActive(active: Boolean) {
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.WAS_VPN_ACTIVE] = active
        }
    }

    suspend fun setLastKnownVersionCode(versionCode: Int) {
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.LAST_KNOWN_VERSION_CODE] = versionCode
        }
    }

    suspend fun setLastUpdateCheckMs(timestampMs: Long) {
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.LAST_UPDATE_CHECK_MS] = timestampMs
        }
    }

    suspend fun setDismissedUpdateTag(tag: String) {
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.DISMISSED_UPDATE_TAG] = tag.trim()
        }
    }

    suspend fun resetToDefaults() {
        context.vlessDataStore.edit { prefs ->
            prefs.remove(Keys.ROUTING_MODE)
            prefs.remove(Keys.AUTO_CONNECT_ON_BOOT)
            prefs.remove(Keys.DISMISSED_UPDATE_TAG)
        }
    }
}
