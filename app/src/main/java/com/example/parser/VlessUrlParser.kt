package com.example.parser

import com.example.data.VlessProfile
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID

object VlessUrlParser {

    sealed interface ParseResult {
        data class Success(val profile: VlessProfile) : ParseResult
        data class Error(val message: String) : ParseResult
    }

    private val SUPPORTED_TRANSPORTS = setOf("tcp", "splithttp", "xhttp", "grpc", "ws", "httpupgrade")

    fun parseWithResult(url: String): ParseResult {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) {
            return ParseResult.Error("Ссылка не может быть пустой.")
        }
        if (!cleanUrl.startsWith("vless://", ignoreCase = true)) {
            return ParseResult.Error("Неверный формат: ссылка должна начинаться с vless://")
        }

        return try {
            val uuidStart = 8
            val atIndex = cleanUrl.indexOf('@', startIndex = uuidStart)
            if (atIndex == -1 || atIndex <= uuidStart) {
                return ParseResult.Error("Не найден UUID пользователя перед символом @.")
            }
            val uuid = cleanUrl.substring(uuidStart, atIndex).trim()
            if (uuid.isEmpty()) {
                return ParseResult.Error("UUID не может быть пустым.")
            }
            // Validate standard UUID format if length == 36
            if (uuid.length == 36) {
                try {
                    UUID.fromString(uuid)
                } catch (_: IllegalArgumentException) {
                    return ParseResult.Error("Некорректный формат UUID.")
                }
            }

            var remaining = cleanUrl.substring(atIndex + 1)

            // Parse alias/name from hash #
            var alias = ""
            val hashIndex = remaining.indexOf('#')
            if (hashIndex != -1) {
                val rawFragment = remaining.substring(hashIndex + 1)
                alias = decodeSafely(rawFragment)
                remaining = remaining.substring(0, hashIndex)
            }

            // Separate query parameters
            var queryStr = ""
            val queryIndex = remaining.indexOf('?')
            if (queryIndex != -1) {
                queryStr = remaining.substring(queryIndex + 1)
                remaining = remaining.substring(0, queryIndex)
            }

            // Parse host and port (supporting IPv6 [::1]:443 as well as host:port)
            val server: String
            val port: Int
            val trimmedHostPort = remaining.trim()
            if (trimmedHostPort.startsWith("[")) {
                val closeBracket = trimmedHostPort.indexOf(']')
                if (closeBracket == -1) {
                    return ParseResult.Error("Некорректный IPv6-адрес сервера.")
                }
                server = trimmedHostPort.substring(1, closeBracket).trim()
                val afterBracket = trimmedHostPort.substring(closeBracket + 1).trim()
                port = if (afterBracket.startsWith(":")) {
                    afterBracket.substring(1).toIntOrNull()
                        ?: return ParseResult.Error("Некорректный порт сервера.")
                } else {
                    443
                }
            } else {
                val colonIndex = trimmedHostPort.lastIndexOf(':')
                if (colonIndex != -1) {
                    server = trimmedHostPort.substring(0, colonIndex).trim()
                    val portStr = trimmedHostPort.substring(colonIndex + 1).trim()
                    port = portStr.toIntOrNull()
                        ?: return ParseResult.Error("Некорректный порт сервера: $portStr")
                } else {
                    server = trimmedHostPort
                    port = 443
                }
            }

            if (server.isEmpty()) {
                return ParseResult.Error("Адрес сервера не указан.")
            }
            if (port !in 1..65535) {
                return ParseResult.Error("Порт должен быть в диапазоне 1–65535.")
            }

            // Parse query parameters
            val params = mutableMapOf<String, String>()
            if (queryStr.isNotEmpty()) {
                val pairs = queryStr.split("&")
                for (pair in pairs) {
                    val eqIndex = pair.indexOf('=')
                    if (eqIndex != -1) {
                        val key = pair.substring(0, eqIndex).lowercase(Locale.ROOT).trim()
                        val value = decodeSafely(pair.substring(eqIndex + 1)).trim()
                        params[key] = value
                    }
                }
            }

            val rawType = (params["type"] ?: "tcp").lowercase(Locale.ROOT)
            val type = if (rawType in SUPPORTED_TRANSPORTS) rawType else "tcp"
            val security = (params["security"] ?: "none").lowercase(Locale.ROOT)
            val sni = params["sni"] ?: ""
            val pbk = params["pbk"] ?: ""
            val sid = params["sid"] ?: ""
            val fp = params["fp"] ?: "chrome"
            val path = params["path"] ?: ""
            val serviceName = params["servicename"] ?: params["service_name"] ?: ""
            val hostStr = params["host"] ?: ""
            val flow = params["flow"] ?: ""
            val alpn = params["alpn"] ?: ""
            val xhttpMode = (params["mode"] ?: "auto").ifEmpty { "auto" }
            val allowInsecure = params["allowinsecure"] == "1" ||
                params["allowinsecure"].equals("true", ignoreCase = true) ||
                params["insecure"] == "1" ||
                params["insecure"].equals("true", ignoreCase = true)

            if (security == "reality" && pbk.isEmpty()) {
                return ParseResult.Error("Для Reality не указан публичный ключ (pbk).")
            }

            val finalName = if (alias.isNotEmpty()) alias else "$server:$port"

            ParseResult.Success(
                VlessProfile.createSecure(
                    name = finalName,
                    server = server,
                    port = port,
                    uuidStr = uuid,
                    type = type,
                    security = security,
                    sni = sni,
                    pbkStr = pbk,
                    sid = sid,
                    fp = fp,
                    path = path,
                    serviceName = serviceName,
                    host = hostStr,
                    isSelected = false,
                    flow = flow,
                    alpn = alpn,
                    allowInsecure = allowInsecure,
                    xhttpMode = xhttpMode
                )
            )
        } catch (e: Exception) {
            ParseResult.Error("Ошибка разбора ссылки: ${e.message ?: "неизвестная ошибка"}")
        }
    }

    fun parse(url: String): VlessProfile? {
        return (parseWithResult(url) as? ParseResult.Success)?.profile
    }

    data class BatchParseResult(
        val profiles: List<VlessProfile>,
        val errorCount: Int,
        val firstError: String? = null
    )

    /**
     * Parses one or multiple vless:// links from plain text or a Base64-encoded subscription payload.
     */
    fun parseMultiple(rawInput: String): BatchParseResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return BatchParseResult(emptyList(), 1, "Текст или ссылка не могут быть пустыми.")
        }

        val normalizedText = if (trimmed.contains("vless://", ignoreCase = true)) {
            trimmed
        } else {
            decodeBase64Payload(trimmed) ?: trimmed
        }

        val lines = normalizedText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()

        if (lines.isEmpty()) {
            return BatchParseResult(emptyList(), 1, "Не найдено ни одной ссылки vless://.")
        }

        val profiles = mutableListOf<VlessProfile>()
        var errorCount = 0
        var firstError: String? = null

        for (line in lines) {
            when (val res = parseWithResult(line)) {
                is ParseResult.Success -> profiles.add(res.profile)
                is ParseResult.Error -> {
                    errorCount++
                    if (firstError == null) firstError = res.message
                }
            }
        }

        return BatchParseResult(profiles, errorCount, firstError)
    }

    fun toUrl(profile: VlessProfile): String {
        val encodedHost = if (profile.server.contains(":") && !profile.server.startsWith("[")) {
            "[${profile.server}]"
        } else {
            profile.server
        }
        val params = linkedMapOf<String, String>()
        params["type"] = profile.type.ifEmpty { "tcp" }
        params["security"] = profile.security.ifEmpty { "none" }
        params["encryption"] = "none"
        if (profile.type == "xhttp" || profile.type == "splithttp") {
            params["mode"] = profile.xhttpMode.ifEmpty { "auto" }
        }
        if (profile.path.isNotEmpty()) params["path"] = profile.path
        if (profile.host.isNotEmpty()) params["host"] = profile.host
        if (profile.serviceName.isNotEmpty()) params["serviceName"] = profile.serviceName
        if (profile.sni.isNotEmpty()) params["sni"] = profile.sni
        if (profile.fp.isNotEmpty()) params["fp"] = profile.fp
        if (profile.security == "reality") {
            if (profile.pbk.isNotEmpty()) params["pbk"] = profile.pbk
            if (profile.sid.isNotEmpty()) params["sid"] = profile.sid
        }
        if (profile.flow.isNotEmpty()) params["flow"] = profile.flow
        if (profile.alpn.isNotEmpty()) params["alpn"] = profile.alpn
        if (profile.allowInsecure) params["allowInsecure"] = "1"

        val query = params.entries.joinToString("&") { (k, v) ->
            "$k=${java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")}"
        }
        val fragment = java.net.URLEncoder.encode(profile.name, "UTF-8").replace("+", "%20")
        return "vless://${profile.uuid}@$encodedHost:${profile.port}?$query#$fragment"
    }

    private fun decodeBase64Payload(raw: String): String? {
        val compact = raw.replace("\\s+".toRegex(), "")
        val padded = when (compact.length % 4) {
            2 -> "$compact=="
            3 -> "$compact="
            else -> compact
        }
        val decoders = listOf(
            java.util.Base64.getDecoder(),
            java.util.Base64.getUrlDecoder()
        )
        for (decoder in decoders) {
            try {
                val decoded = String(decoder.decode(padded), Charsets.UTF_8)
                if (decoded.contains("vless://", ignoreCase = true)) {
                    return decoded
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun decodeSafely(raw: String): String {
        return try {
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            raw
        }
    }
}
