package com.example.network

import com.example.data.VlessProfile
import com.example.parser.VlessUrlParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI

object SubscriptionFetcher {

    sealed interface FetchResult {
        data class Success(val profiles: List<VlessProfile>, val errorCount: Int) : FetchResult
        data class Error(val message: String) : FetchResult
    }

    fun isSubscriptionUrl(input: String): Boolean {
        val trimmed = input.trim().lowercase()
        return trimmed.startsWith("https://") || trimmed.startsWith("http://")
    }

    suspend fun fetch(url: String, timeoutMs: Int = 10_000): FetchResult = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (!isSubscriptionUrl(cleanUrl)) {
            return@withContext FetchResult.Error("Подписка должна начинаться с https:// или http://")
        }

        var conn: HttpURLConnection? = null
        return@withContext try {
            conn = (URI(cleanUrl).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "vlessok/1.0")
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext FetchResult.Error("Сервер подписки вернул код $code")
            }

            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = VlessUrlParser.parseMultiple(body)
            if (parsed.profiles.isEmpty()) {
                FetchResult.Error(parsed.firstError ?: "В подписке не найдено ни одного VLESS-профиля.")
            } else {
                FetchResult.Success(parsed.profiles, parsed.errorCount)
            }
        } catch (e: Exception) {
            FetchResult.Error("Ошибка загрузки подписки: ${e.message ?: "нет ответа"}")
        } finally {
            conn?.disconnect()
        }
    }
}
