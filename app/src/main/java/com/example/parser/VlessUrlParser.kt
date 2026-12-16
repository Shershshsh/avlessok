package com.example.parser

import com.example.data.VlessProfile
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

object VlessUrlParser {

    sealed interface ParseResult {
        data class Success(val profile: VlessProfile) : ParseResult
        data class Error(val message: String) : ParseResult
    }

    private val SUPPORTED_TRANSPORTS = setOf("tcp", "splithttp", "xhttp", "grpc", "ws", "httpupgrade")

    fun isSupportedProfileUri(url: String): Boolean {
        val clean = url.trim().lowercase(Locale.ROOT)
        return clean.startsWith("vless://") ||
            clean.startsWith("hysteria2://") ||
            clean.startsWith("hy2://")
    }

    fun parseWithResult(url: String): ParseResult {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) {
            return ParseResult.Error("Ссылка не может быть пустой.")
        }
        return when {
            cleanUrl.startsWith("vless://", ignoreCase = true) -> parseVless(cleanUrl)
            cleanUrl.startsWith("hysteria2://", ignoreCase = true) -> parseHysteria2(cleanUrl, 12)
            cleanUrl.startsWith("hy2://", ignoreCase = true) -> parseHysteria2(cleanUrl, 6)
            else -> ParseResult.Error("Неверный формат: ссылка должна начинаться с vless://, hysteria2:// или hy2://")
        }
    }

    private fun parseVless(cleanUrl: String): ParseResult {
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
            if (!isValidUuid(uuid)) {
                return ParseResult.Error("Некорректный формат UUID.")
            }

            val parsedTarget = splitHostQueryFragment(cleanUrl.substring(atIndex + 1))
                ?: return ParseResult.Error("Некорректный адрес или порт сервера.")
            val (server, port, params, alias) = parsedTarget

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
            val spiderX = (params["spx"] ?: params["spiderx"] ?: "/").ifEmpty { "/" }
            val extra = params["extra"] ?: ""
            val encryption = (params["encryption"] ?: "none").ifEmpty { "none" }
            val pqv = params["pqv"] ?: params["mldsa65verify"] ?: ""
            val allowInsecure = isTruthy(params["allowinsecure"]) || isTruthy(params["insecure"])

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
                    xhttpMode = xhttpMode,
                    spiderX = spiderX,
                    extra = extra,
                    protocol = VlessProfile.PROTOCOL_VLESS,
                    encryption = encryption,
                    pqv = pqv
                )
            )
        } catch (e: Exception) {
            ParseResult.Error("Ошибка разбора VLESS-ссылки: ${e.message ?: "неизвестная ошибка"}")
        }
    }

    private fun parseHysteria2(cleanUrl: String, schemeLength: Int): ParseResult {
        return try {
            val body = cleanUrl.substring(schemeLength)
            val authorityEnd = listOf(body.indexOf('?'), body.indexOf('#'))
                .filter { it >= 0 }
                .minOrNull() ?: body.length
            val authority = body.substring(0, authorityEnd)
            val atIndex = authority.lastIndexOf('@')
            if (atIndex <= 0) {
                return ParseResult.Error("Для Hysteria 2 не указан пароль (auth) перед символом @.")
            }

            val auth = decodeSafely(authority.substring(0, atIndex)).trim()
            if (auth.isEmpty()) {
                return ParseResult.Error("Пароль Hysteria 2 не может быть пустым.")
            }

            val hostRest = body.substring(atIndex + 1)
            val parsedTarget = splitHostQueryFragment(hostRest)
                ?: return ParseResult.Error("Некорректный адрес или порт сервера Hysteria 2.")
            val (server, port, params, alias) = parsedTarget

            val sni = params["sni"] ?: params["peer"] ?: ""
            val allowInsecure = isTruthy(params["insecure"]) || isTruthy(params["allowinsecure"])
            val obfsType = (params["obfs"] ?: "").lowercase(Locale.ROOT).trim()
            val obfsPassword = params["obfs-password"] ?: params["obfspassword"] ?: ""
            val mport = (params["mport"] ?: params["ports"] ?: "").trim()
            val alpn = params["alpn"] ?: ""
            val upMbps = parseMbps(params["upmbps"] ?: params["up"])
            val downMbps = parseMbps(params["downmbps"] ?: params["down"])

            if (obfsType == "salamander" && obfsPassword.isEmpty()) {
                return ParseResult.Error("Для обфускации Salamander не указан obfs-password.")
            }

            val finalName = if (alias.isNotEmpty()) alias else "$server:$port"

            ParseResult.Success(
                VlessProfile.createSecure(
                    name = finalName,
                    server = server,
                    port = port,
                    uuidStr = auth,
                    type = "quic",
                    security = "tls",
                    sni = sni,
                    alpn = alpn,
                    allowInsecure = allowInsecure,
                    protocol = VlessProfile.PROTOCOL_HYSTERIA2,
                    obfsType = obfsType,
                    obfsPasswordStr = obfsPassword,
                    upMbps = upMbps,
                    downMbps = downMbps,
                    mport = mport
                )
            )
        } catch (e: Exception) {
            ParseResult.Error("Ошибка разбора Hysteria 2: ${e.message ?: "неизвестная ошибка"}")
        }
    }

    private data class ParsedTarget(
        val server: String,
        val port: Int,
        val params: Map<String, String>,
        val alias: String
    )

    private fun splitHostQueryFragment(raw: String): ParsedTarget? {
        var remaining = raw
        var alias = ""
        val hashIndex = remaining.indexOf('#')
        if (hashIndex != -1) {
            alias = decodeSafely(remaining.substring(hashIndex + 1))
            remaining = remaining.substring(0, hashIndex)
        }

        var queryStr = ""
        val queryIndex = remaining.indexOf('?')
        if (queryIndex != -1) {
            queryStr = remaining.substring(queryIndex + 1)
            remaining = remaining.substring(0, queryIndex)
        }

        // Strip optional trailing slash before query (common in hy2://auth@host:443/?...)
        val trimmedHostPort = remaining.trim().trimEnd('/')
        if (trimmedHostPort.isEmpty()) return null

        val server: String
        val port: Int
        if (trimmedHostPort.startsWith("[")) {
            val closeBracket = trimmedHostPort.indexOf(']')
            if (closeBracket == -1) return null
            server = trimmedHostPort.substring(1, closeBracket).trim()
            val afterBracket = trimmedHostPort.substring(closeBracket + 1).trim()
            port = if (afterBracket.startsWith(":")) {
                afterBracket.substring(1).toIntOrNull() ?: return null
            } else if (afterBracket.isEmpty()) {
                443
            } else {
                return null
            }
        } else {
            val colonIndex = trimmedHostPort.lastIndexOf(':')
            if (colonIndex != -1) {
                server = trimmedHostPort.substring(0, colonIndex).trim()
                val portStr = trimmedHostPort.substring(colonIndex + 1).trim()
                port = portStr.toIntOrNull() ?: return null
            } else {
                server = trimmedHostPort
                port = 443
            }
        }

        if (server.isEmpty() || port !in 1..65535) return null

        val params = mutableMapOf<String, String>()
        if (queryStr.isNotEmpty()) {
            for (pair in queryStr.split("&")) {
                val eqIndex = pair.indexOf('=')
                if (eqIndex != -1) {
                    val key = pair.substring(0, eqIndex).lowercase(Locale.ROOT).trim()
                    val value = decodeSafely(pair.substring(eqIndex + 1)).trim()
                    params[key] = value
                }
            }
        }

        return ParsedTarget(server, port, params, alias)
    }

    private fun isTruthy(value: String?): Boolean {
        return value == "1" || value.equals("true", ignoreCase = true)
    }

    private fun parseMbps(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val digits = raw.trim().takeWhile { it.isDigit() }
        return digits.toIntOrNull()?.coerceIn(0, 10_000) ?: 0
    }

    fun parse(url: String): VlessProfile? {
        return (parseWithResult(url) as? ParseResult.Success)?.profile
    }

    data class BatchParseResult(
        val profiles: List<VlessProfile>,
        val errorCount: Int,
        val firstError: String? = null
    )

    private val EMBEDDED_URI_REGEX = Regex(
        """(?i)(?:vless|hysteria2|hy2)://[^\s<>"'`]+"""
    )

    private val MPORT_TOKEN_REGEX = Regex("""^\d{1,5}(?:[-:]\d{1,5})?$""")

    /**
     * Validates a Hysteria 2 port-hopping specification such as "20000-50000" or "20000-30000,40000:45000,50000".
     * Blank input is valid (means port hopping is disabled).
     */
    fun isValidMport(mport: String): Boolean {
        val trimmed = mport.trim()
        if (trimmed.isEmpty()) return true
        val tokens = trimmed.split(',').map { it.trim() }
        if (tokens.any { it.isEmpty() }) return false
        return tokens.all { token ->
            if (!MPORT_TOKEN_REGEX.matches(token)) return false
            val sepIndex = token.indexOfFirst { it == '-' || it == ':' }
            if (sepIndex == -1) {
                val port = token.toIntOrNull() ?: return@all false
                port in 1..65535
            } else {
                val start = token.substring(0, sepIndex).toIntOrNull() ?: return@all false
                val end = token.substring(sepIndex + 1).toIntOrNull() ?: return@all false
                start in 1..65535 && end in 1..65535 && start <= end
            }
        }
    }

    /**
     * Parses one or multiple vless://, hysteria2://, or hy2:// links from plain text,
     * messy chat/Telegram messages, or a Base64-encoded subscription payload.
     */
    fun parseMultiple(rawInput: String): BatchParseResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return BatchParseResult(emptyList(), 1, "Текст или ссылка не могут быть пустыми.")
        }

        val normalizedText = if (containsSupportedScheme(trimmed)) {
            trimmed
        } else {
            decodeBase64Payload(trimmed) ?: trimmed
        }

        val rawLines = normalizedText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()

        if (rawLines.isEmpty()) {
            return BatchParseResult(emptyList(), 1, "Не найдено ни одной ссылки vless:// или hysteria2://.")
        }

        val hasAnyScheme = containsSupportedScheme(normalizedText)
        val candidates = mutableListOf<String>()

        if (hasAnyScheme) {
            for (line in rawLines) {
                if (isSupportedProfileUri(line)) {
                    // Preserve full line so spaces in #alias fragments stay intact
                    candidates.add(line)
                } else if (containsSupportedScheme(line)) {
                    EMBEDDED_URI_REGEX.findAll(line).forEach { match ->
                        val cleaned = match.value.trimEnd('.', ',', ';', ')', ']', '}')
                        if (cleaned.isNotEmpty()) candidates.add(cleaned)
                    }
                } else if (line.contains("://")) {
                    // Unsupported URI scheme (e.g. bad://, vmess://) still counts as an error
                    candidates.add(line)
                }
                // Pure prose lines without URI schemes in Telegram/chat messages are skipped quietly
            }
        } else {
            candidates.addAll(rawLines)
        }

        if (candidates.isEmpty()) {
            return BatchParseResult(emptyList(), 1, "Не найдено ни одной ссылки vless:// или hysteria2://.")
        }

        val profiles = mutableListOf<VlessProfile>()
        var errorCount = 0
        var firstError: String? = null

        for (candidate in candidates) {
            when (val res = parseWithResult(candidate)) {
                is ParseResult.Success -> profiles.add(res.profile)
                is ParseResult.Error -> {
                    errorCount++
                    if (firstError == null) firstError = res.message
                }
            }
        }

        return BatchParseResult(profiles, errorCount, firstError)
    }

    private fun containsSupportedScheme(text: String): Boolean {
        return text.contains("vless://", ignoreCase = true) ||
            text.contains("hysteria2://", ignoreCase = true) ||
            text.contains("hy2://", ignoreCase = true)
    }

    fun toUrl(profile: VlessProfile): String {
        val encodedHost = if (profile.server.contains(":") && !profile.server.startsWith("[")) {
            "[${profile.server}]"
        } else {
            profile.server
        }
        val fragment = encodePart(profile.name)

        if (profile.isHysteria2) {
            val params = linkedMapOf<String, String>()
            if (profile.sni.isNotEmpty()) params["sni"] = profile.sni
            if (profile.allowInsecure) params["insecure"] = "1"
            if (profile.obfsType.isNotEmpty()) {
                params["obfs"] = profile.obfsType
                if (profile.obfsPassword.isNotEmpty()) {
                    params["obfs-password"] = profile.obfsPassword
                }
            }
            if (profile.mport.isNotEmpty()) params["mport"] = profile.mport
            if (profile.upMbps > 0) params["upmbps"] = profile.upMbps.toString()
            if (profile.downMbps > 0) params["downmbps"] = profile.downMbps.toString()
            if (profile.alpn.isNotEmpty()) params["alpn"] = profile.alpn

            val query = params.entries.joinToString("&") { (k, v) -> "$k=${encodePart(v)}" }
            val queryPart = if (query.isNotEmpty()) "?$query" else ""
            val encodedAuth = encodePart(profile.password)
            return "hysteria2://$encodedAuth@$encodedHost:${profile.port}/$queryPart#$fragment"
        }

        val params = linkedMapOf<String, String>()
        params["type"] = profile.type.ifEmpty { "tcp" }
        params["security"] = profile.security.ifEmpty { "none" }
        params["encryption"] = profile.encryption.ifEmpty { "none" }
        if (profile.type == "xhttp" || profile.type == "splithttp") {
            params["mode"] = profile.xhttpMode.ifEmpty { "auto" }
            if (profile.extra.isNotEmpty()) params["extra"] = profile.extra
        }
        if (profile.path.isNotEmpty()) params["path"] = profile.path
        if (profile.host.isNotEmpty()) params["host"] = profile.host
        if (profile.serviceName.isNotEmpty()) params["serviceName"] = profile.serviceName
        if (profile.sni.isNotEmpty()) params["sni"] = profile.sni
        if (profile.fp.isNotEmpty()) params["fp"] = profile.fp
        if (profile.security == "reality") {
            if (profile.pbk.isNotEmpty()) params["pbk"] = profile.pbk
            if (profile.sid.isNotEmpty()) params["sid"] = profile.sid
            if (profile.pqv.isNotEmpty()) params["pqv"] = profile.pqv
            if (profile.spiderX.isNotEmpty() && profile.spiderX != "/") params["spx"] = profile.spiderX
        }
        if (profile.flow.isNotEmpty()) params["flow"] = profile.flow
        if (profile.alpn.isNotEmpty()) params["alpn"] = profile.alpn
        if (profile.allowInsecure) params["allowInsecure"] = "1"

        val query = params.entries.joinToString("&") { (k, v) -> "$k=${encodePart(v)}" }
        return "vless://${profile.uuid}@$encodedHost:${profile.port}?$query#$fragment"
    }

    private fun encodePart(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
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
                if (containsSupportedScheme(decoded)) {
                    return decoded
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun isValidUuid(uuid: String): Boolean {
        val trimmed = uuid.trim()
        if (trimmed.isEmpty()) return false
        return if (trimmed.length == 36) {
            try {
                UUID.fromString(trimmed)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
        } else {
            // Allow custom short/non-standard VLESS IDs if non-whitespace
            trimmed.none { it.isWhitespace() }
        }
    }

    private fun decodeSafely(raw: String): String {
        return try {
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            raw
        }
    }
}
