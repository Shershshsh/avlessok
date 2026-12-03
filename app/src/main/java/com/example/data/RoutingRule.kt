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
         * Normalizes a string input based on its type.
         * For DOMAIN rules, strips "http://", "https://", "www." and trailing slashes, queries, paths.
         */
        fun normalize(type: String, input: String): String {
            val trimmed = input.trim().lowercase(Locale.ROOT)
            if (type != TYPE_DOMAIN) return trimmed

            var domain = trimmed
            if (domain.startsWith("https://")) {
                domain = domain.substring(8)
            } else if (domain.startsWith("http://")) {
                domain = domain.substring(7)
            }
            
            if (domain.startsWith("www.")) {
                domain = domain.substring(4)
            }
            
            // Remove port, path, parameters if any
            val firstSlash = domain.indexOf('/')
            if (firstSlash != -1) {
                domain = domain.substring(0, firstSlash)
            }
            
            val colon = domain.indexOf(':')
            if (colon != -1) {
                domain = domain.substring(0, colon)
            }
            
            val questionMark = domain.indexOf('?')
            if (questionMark != -1) {
                domain = domain.substring(0, questionMark)
            }
            
            return domain.trim()
        }
    }
}
