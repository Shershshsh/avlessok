package com.example.network

import com.example.BuildConfig
import com.example.data.VlessProfile
import com.example.parser.VlessUrlParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64

/**
 * Fetches VLESS / Hysteria 2 subscription payloads over HTTP/HTTPS with payload-size guarding
 * and parses subscription-userinfo / profile-title headers.
 */
object SubscriptionFetcher {

    private const val MAX_PAYLOAD_BYTES = 5 * 1024 * 1024 // 5 MB safety limit
    private const val MAX_REDIRECTS = 5

    data class SubscriptionMetadata(
        val title: String? = null,
        val uploadBytes: Long = 0L,
        val downloadBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val expireEpochSec: Long = 0L
    )

    sealed interface FetchResult {
        data class Success(
            val profiles: List<VlessProfile>,
            val errorCount: Int,
            val metadata: SubscriptionMetadata = SubscriptionMetadata()
        ) : FetchResult

        data class Error(val message: String) : FetchResult
    }

    fun isSubscriptionUrl(input: String): Boolean {
        val trimmed = input.trim().lowercase()
        return trimmed.startsWith("https://") || trimmed.startsWith("http://")
    }

    fun defaultSubscriptionName(url: String): String {
        return try {
            val host = URI(url.trim()).host.orEmpty()
            host.removePrefix("www.").ifBlank { "Подписка" }
        } catch (_: Exception) {
            "Подписка"
        }
    }

    fun parseUserInfoHeader(header: String?): SubscriptionMetadata {
        if (header.isNullOrBlank()) return SubscriptionMetadata()
        var upload = 0L
        var download = 0L
        var total = 0L
        var expire = 0L
        for (part in header.split(";")) {
            val kv = part.trim().split("=", limit = 2)
            if (kv.size != 2) continue
            val key = kv[0].trim().lowercase()
            val num = kv[1].trim().toLongOrNull()?.coerceAtLeast(0L) ?: continue
            when (key) {
                "upload" -> upload = num
                "download" -> download = num
                "total" -> total = num
                "expire" -> expire = num
            }
        }
        return SubscriptionMetadata(
            uploadBytes = upload,
            downloadBytes = download,
            totalBytes = total,
            expireEpochSec = expire
        )
    }

    fun parseProfileTitleHeader(header: String?): String? {
        val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.startsWith("base64:", ignoreCase = true)) {
            val encoded = raw.substring(7).trim()
            val padded = when (encoded.length % 4) {
                2 -> "$encoded=="
                3 -> "$encoded="
                else -> encoded
            }
            for (decoder in listOf(Base64.getDecoder(), Base64.getUrlDecoder())) {
                try {
                    val decoded = String(decoder.decode(padded), Charsets.UTF_8).trim()
                    if (decoded.isNotEmpty()) return decoded
                } catch (_: Exception) {
                }
            }
        }
        return try {
            java.net.URLDecoder.decode(raw, "UTF-8").trim().ifEmpty { raw }
        } catch (_: Exception) {
            raw
        }
    }

    suspend fun fetch(
        url: String,
        timeoutMs: Int = 10_000,
        fallbackProxyPort: Int? = null
    ): FetchResult = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (!isSubscriptionUrl(cleanUrl)) {
            return@withContext FetchResult.Error("Подписка должна начинаться с https:// или http://")
        }

        val directResult = fetchOnce(cleanUrl, timeoutMs, proxy = null)
        if (directResult is FetchResult.Success || fallbackProxyPort == null) {
            return@withContext directResult
        }

        val socksProxy = java.net.Proxy(
            java.net.Proxy.Type.SOCKS,
            java.net.InetSocketAddress("127.0.0.1", fallbackProxyPort)
        )
        val proxyResult = fetchOnce(cleanUrl, timeoutMs, proxy = socksProxy)
        if (proxyResult is FetchResult.Success) proxyResult else directResult
    }

    private fun fetchOnce(
        startUrl: String,
        timeoutMs: Int,
        proxy: java.net.Proxy?
    ): FetchResult {
        var currentUri = try {
            URI(startUrl)
        } catch (_: Exception) {
            return FetchResult.Error("Некорректный URL подписки.")
        }

        var conn: HttpURLConnection? = null
        return try {
            for (redirects in 0..MAX_REDIRECTS) {
                conn?.disconnect()
                val url = currentUri.toURL()
                conn = ((if (proxy != null) url.openConnection(proxy) else url.openConnection()) as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "vlessok/${BuildConfig.VERSION_NAME}")
                }

                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")?.trim()
                    if (location.isNullOrEmpty() || redirects >= MAX_REDIRECTS) {
                        return FetchResult.Error("Слишком много перенаправлений при загрузке подписки.")
                    }
                    val nextUri = currentUri.resolve(location)
                    val scheme = nextUri.scheme?.lowercase()
                    if (scheme != "http" && scheme != "https") {
                        return FetchResult.Error("Неподдерживаемая схема перенаправления: $scheme")
                    }
                    currentUri = nextUri
                    continue
                }

                if (code !in 200..299) {
                    return FetchResult.Error("Сервер подписки вернул код $code")
                }

                val userInfo = parseUserInfoHeader(
                    conn.getHeaderField("subscription-userinfo")
                        ?: conn.getHeaderField("Subscription-Userinfo")
                )
                val title = parseProfileTitleHeader(
                    conn.getHeaderField("profile-title")
                        ?: conn.getHeaderField("Profile-Title")
                )
                val metadata = userInfo.copy(title = title)

                val body = readLimitedUtf8(conn)
                    ?: return FetchResult.Error("Ответ сервера подписки превышает допустимый размер (5 МБ).")

                val parsed = VlessUrlParser.parseMultiple(body)
                return if (parsed.profiles.isEmpty()) {
                    FetchResult.Error(parsed.firstError ?: "В подписке не найдено ни одного VLESS или Hysteria 2 профиля.")
                } else {
                    FetchResult.Success(parsed.profiles, parsed.errorCount, metadata)
                }
            }
            FetchResult.Error("Слишком много перенаправлений при загрузке подписки.")
        } catch (e: Exception) {
            FetchResult.Error("Ошибка загрузки подписки: ${e.message ?: "нет ответа"}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun readLimitedUtf8(conn: HttpURLConnection): String? {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        conn.inputStream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > MAX_PAYLOAD_BYTES) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
