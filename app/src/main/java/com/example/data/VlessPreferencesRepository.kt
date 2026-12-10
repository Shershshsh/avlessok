package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.network.MtuDetector
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vlessDataStore: DataStore<Preferences> by preferencesDataStore(name = "vless_settings")

data class VpnSettings(
    val routingMode: String = "RULE",
    val dnsLeakProtection: Boolean = true,
    val blockIpv6: Boolean = true,
    val mtu: Int = MtuDetector.AUTO_MTU,
    val autoConnectOnBoot: Boolean = false
)

class VlessPreferencesRepository(private val context: Context) {

    private object Keys {
        val ROUTING_MODE = stringPreferencesKey("routing_mode")
        val DNS_LEAK_PROTECTION = booleanPreferencesKey("dns_leak_protection")
        val BLOCK_IPV6 = booleanPreferencesKey("block_ipv6")
        val MTU = intPreferencesKey("tun_mtu")
        val AUTO_CONNECT_ON_BOOT = booleanPreferencesKey("auto_connect_on_boot")
    }

    val settingsFlow: Flow<VpnSettings> = context.vlessDataStore.data.map { prefs ->
        VpnSettings(
            routingMode = prefs[Keys.ROUTING_MODE] ?: "RULE",
            dnsLeakProtection = prefs[Keys.DNS_LEAK_PROTECTION] ?: true,
            blockIpv6 = prefs[Keys.BLOCK_IPV6] ?: true,
            mtu = MtuDetector.normalizeConfiguredMtu(prefs[Keys.MTU] ?: MtuDetector.AUTO_MTU),
            autoConnectOnBoot = prefs[Keys.AUTO_CONNECT_ON_BOOT] ?: false
        )
    }

    suspend fun setRoutingMode(mode: String) {
        val normalized = if (mode.equals("GLOBAL", ignoreCase = true)) "GLOBAL" else "RULE"
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.ROUTING_MODE] = normalized
        }
    }

    suspend fun setDnsLeakProtection(enabled: Boolean) {
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.DNS_LEAK_PROTECTION] = enabled
        }
    }

    suspend fun setBlockIpv6(enabled: Boolean) {
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.BLOCK_IPV6] = enabled
        }
    }

    suspend fun setMtu(mtu: Int) {
        val normalized = MtuDetector.normalizeConfiguredMtu(mtu)
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.MTU] = normalized
        }
    }

    suspend fun setAutoConnectOnBoot(enabled: Boolean) {
        context.vlessDataStore.edit { prefs ->
            prefs[Keys.AUTO_CONNECT_ON_BOOT] = enabled
        }
    }
}
