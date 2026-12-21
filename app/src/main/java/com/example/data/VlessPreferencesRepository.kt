package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vlessDataStore: DataStore<Preferences> by preferencesDataStore(name = "vless_settings")

data class VpnSettings(
    val routingMode: String = "RULE",
    val autoConnectOnBoot: Boolean = false
)

class VlessPreferencesRepository(private val context: Context) {

    private object Keys {
        val ROUTING_MODE = stringPreferencesKey("routing_mode")
        val AUTO_CONNECT_ON_BOOT = booleanPreferencesKey("auto_connect_on_boot")
    }

    val settingsFlow: Flow<VpnSettings> = context.vlessDataStore.data.map { prefs ->
        VpnSettings(
            routingMode = prefs[Keys.ROUTING_MODE] ?: "RULE",
            autoConnectOnBoot = prefs[Keys.AUTO_CONNECT_ON_BOOT] ?: false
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

    suspend fun resetToDefaults() {
        context.vlessDataStore.edit { prefs ->
            prefs.clear()
        }
    }
}
