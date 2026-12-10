package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.net.NetworkInterface

/**
 * Automatically determines an optimal VPN TUN MTU based on the active Android network's
 * LinkProperties/NetworkInterface MTU and transport type (Wi-Fi, Cellular, Ethernet, VPN),
 * subtracting encapsulation overhead to avoid PMTUD blackholes on LTE/5G/PPPoE links.
 */
object MtuDetector {

    const val AUTO_MTU = 0
    const val MIN_MTU = 1280
    const val MAX_MTU = 1500
    const val TUNNEL_OVERHEAD_BYTES = 80

    const val DEFAULT_WIFI_MTU = 1420
    const val DEFAULT_CELLULAR_MTU = 1380
    const val DEFAULT_FALLBACK_MTU = 1400

    val PRESET_OPTIONS = listOf(AUTO_MTU, 1280, 1380, 1420, 1500)

    data class MtuDetectionResult(
        val mtu: Int,
        val rawLinkMtu: Int,
        val transportLabel: String,
        val isAuto: Boolean
    ) {
        fun formatSummary(): String {
            return if (!isAuto) {
                "$mtu (вручную)"
            } else if (rawLinkMtu > 0) {
                "$mtu (авто: $transportLabel $rawLinkMtu)"
            } else {
                "$mtu (авто: $transportLabel)"
            }
        }
    }

    fun normalizeConfiguredMtu(value: Int): Int {
        return if (value == AUTO_MTU) AUTO_MTU else value.coerceIn(MIN_MTU, MAX_MTU)
    }

    /**
     * Pure calculation logic separated for deterministic JVM unit testing.
     */
    fun computeEffectiveMtu(
        configuredMtu: Int,
        rawLinkMtu: Int,
        isCellular: Boolean,
        isWifiOrEthernet: Boolean,
        isVpnUnderlying: Boolean
    ): MtuDetectionResult {
        if (configuredMtu != AUTO_MTU) {
            val clamped = configuredMtu.coerceIn(MIN_MTU, MAX_MTU)
            return MtuDetectionResult(
                mtu = clamped,
                rawLinkMtu = rawLinkMtu.coerceAtLeast(0),
                transportLabel = "Вручную",
                isAuto = false
            )
        }

        val transportLabel = when {
            isVpnUnderlying -> "Вложенный VPN"
            isCellular -> "Мобильная"
            isWifiOrEthernet -> "Wi-Fi/LAN"
            else -> "Сеть"
        }

        if (rawLinkMtu in MIN_MTU..9000) {
            val adjusted = (rawLinkMtu - TUNNEL_OVERHEAD_BYTES).coerceIn(MIN_MTU, MAX_MTU)
            return MtuDetectionResult(
                mtu = adjusted,
                rawLinkMtu = rawLinkMtu,
                transportLabel = transportLabel,
                isAuto = true
            )
        }

        val fallbackMtu = when {
            isVpnUnderlying -> MIN_MTU
            isCellular -> DEFAULT_CELLULAR_MTU
            isWifiOrEthernet -> DEFAULT_WIFI_MTU
            else -> DEFAULT_FALLBACK_MTU
        }
        return MtuDetectionResult(
            mtu = fallbackMtu,
            rawLinkMtu = 0,
            transportLabel = transportLabel,
            isAuto = true
        )
    }

    fun detect(context: Context, configuredMtu: Int = AUTO_MTU): MtuDetectionResult {
        val cm = try {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        } catch (_: Throwable) {
            null
        }

        var rawLinkMtu = 0
        var isCellular = false
        var isWifiOrEthernet = false
        var isVpnUnderlying = false

        if (cm != null) {
            try {
                val activeNetwork = cm.activeNetwork
                if (activeNetwork != null) {
                    val caps = cm.getNetworkCapabilities(activeNetwork)
                    if (caps != null) {
                        isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        isWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        isVpnUnderlying = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    }

                    val linkProps = cm.getLinkProperties(activeNetwork)
                    if (linkProps != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            rawLinkMtu = linkProps.mtu
                        }
                        if (rawLinkMtu <= 0) {
                            val ifaceName = linkProps.interfaceName
                            if (!ifaceName.isNullOrBlank()) {
                                rawLinkMtu = try {
                                    NetworkInterface.getByName(ifaceName)?.mtu ?: 0
                                } catch (_: Throwable) {
                                    0
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Gracefully fall back if OS denies or lacks network state
            }
        }

        return computeEffectiveMtu(
            configuredMtu = configuredMtu,
            rawLinkMtu = rawLinkMtu,
            isCellular = isCellular,
            isWifiOrEthernet = isWifiOrEthernet,
            isVpnUnderlying = isVpnUnderlying
        )
    }
}
