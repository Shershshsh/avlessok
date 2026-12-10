package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.Locale

@Entity(tableName = "routing_rules")
data class RoutingRule(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String, // "DOMAIN", "GEOSITE", "GEOIP", "PROCESS"
    val value: String, // Normalized rule text / expression
    val action: String // "PROXY", "DIRECT", "BLOCK"
) {
    companion object {
        const val TYPE_DOMAIN = "DOMAIN"
        const val TYPE_GEOSITE = "GEOSITE"
        const val TYPE_GEOIP = "GEOIP"
        const val TYPE_PROCESS = "PROCESS"

        const val ACTION_PROXY = "PROXY"
        const val ACTION_DIRECT = "DIRECT"
        const val ACTION_BLOCK = "BLOCK"

        /**
         * Normalizes user-entered routing rule values according to [type]:
         * - [TYPE_DOMAIN]: strips scheme (`http://`/`https://`), `www.`, wildcard `*.`, query/fragment,
         *   path (while preserving IP/CIDR masks), port, and leading/trailing dots.
         * - [TYPE_GEOSITE] / [TYPE_GEOIP]: strips accidental `geosite:` / `geoip:` prefix and lowercases.
         * - [TYPE_PROCESS]: trims package name whitespace.
         */
        fun normalize(type: String, input: String): String {
            val trimmed = input.trim()
            return when (type) {
                TYPE_DOMAIN -> {
                    var value = trimmed.lowercase(Locale.ROOT)
                    if (isIpOrCidr(value)) {
                        return value
                    }
                    if (value.startsWith("https://")) {
                        value = value.substring(8)
                    } else if (value.startsWith("http://")) {
                        value = value.substring(7)
                    }
                    if (value.startsWith("www.")) {
                        value = value.substring(4)
                    }
                    // Strip query, fragment, path, and port in safe order
                    value = value.substringBefore('?')
                        .substringBefore('#')
                        .substringBefore('/')
                    if (value.count { it == ':' } == 1) {
                        value = value.substringBefore(':')
                    }
                    while (value.startsWith("*.")) {
                        value = value.removePrefix("*.")
                    }
                    value = value.trim('.').trim()
                    if (value == "*" || value.contains('*') || value.any { it.isWhitespace() }) {
                        return ""
                    }
                    value
                }
                TYPE_GEOSITE -> {
                    trimmed.lowercase(Locale.ROOT)
                        .removePrefix("geosite:")
                        .trim()
                }
                TYPE_GEOIP -> {
                    trimmed.lowercase(Locale.ROOT)
                        .removePrefix("geoip:")
                        .trim()
                }
                else -> trimmed
            }
        }

        /**
         * Returns true if [value] is a valid IPv4/IPv6 address or CIDR range (e.g. `1.1.1.1`, `10.0.0.0/8`, `2001:db8::/32`).
         */
        fun isIpOrCidr(value: String): Boolean {
            val v = value.trim()
            if (v.isEmpty()) return false
            val slashIdx = v.indexOf('/')
            val addr = if (slashIdx != -1) v.substring(0, slashIdx) else v
            val prefixStr = if (slashIdx != -1) v.substring(slashIdx + 1) else null

            val ipv4Parts = addr.split('.')
            if (ipv4Parts.size == 4 && ipv4Parts.all { part ->
                    part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                        part.toIntOrNull()?.let { it in 0..255 } == true
                }
            ) {
                if (prefixStr == null) return true
                val mask = prefixStr.toIntOrNull() ?: return false
                return mask in 0..32
            }

            if (addr.contains(':') && addr.length >= 2 &&
                addr.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }
            ) {
                if (prefixStr == null) return true
                val mask = prefixStr.toIntOrNull() ?: return false
                return mask in 0..128
            }
            return false
        }

        fun toCidr(value: String): String {
            val v = value.trim()
            return when {
                v.contains('/') -> v
                v.contains(':') -> "$v/128"
                else -> "$v/32"
            }
        }

        /**
         * Deterministic routing priority order so specific rules always override broad categories:
         * 1. Specific domain / IP / CIDR rules (`BLOCK` -> `DIRECT` -> `PROXY`)
         * 2. GeoSite lists (`BLOCK` -> `PROXY` -> `DIRECT`)
         * 3. GeoIP lists (`BLOCK` -> `PROXY` -> `DIRECT`)
         */
        fun sortByPrecedence(rules: List<RoutingRule>): List<RoutingRule> {
            return rules.sortedWith(
                compareBy<RoutingRule>(
                    { typePriority(it.type) },
                    { actionPriority(it.type, it.action) },
                    { it.id }
                )
            )
        }

        private fun typePriority(type: String): Int = when (type) {
            TYPE_DOMAIN -> 0
            TYPE_GEOSITE -> 1
            TYPE_GEOIP -> 2
            else -> 3
        }

        private fun actionPriority(type: String, action: String): Int {
            if (action == ACTION_BLOCK) return 0
            return if (type == TYPE_DOMAIN) {
                when (action) {
                    ACTION_DIRECT -> 1
                    ACTION_PROXY -> 2
                    else -> 3
                }
            } else {
                when (action) {
                    ACTION_PROXY -> 1
                    ACTION_DIRECT -> 2
                    else -> 3
                }
            }
        }
    }
}
