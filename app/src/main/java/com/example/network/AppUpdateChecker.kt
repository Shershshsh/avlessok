package com.example.network

import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks the official GitHub Releases API for newer APK builds of `vlessok`.
 *
 * Play-policy safe design:
 * - Only queries release metadata over HTTPS (`api.github.com/repos/<owner>/<repo>/releases/latest`).
 * - Never downloads or executes APKs inside the app process (no `REQUEST_INSTALL_PACKAGES`, no DCL).
 * - Hands the verified HTTPS download URL off to Android's system browser/downloader via
 *   `Intent.ACTION_VIEW` so the user installs the new APK cleanly on top of the existing installation.
 */
object AppUpdateChecker {

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val MAX_NOTES_LENGTH = 500

    private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
    private val RELEASE_NOTES_CLEANUP_REGEX = Regex("[#*_`>]+")
    private val MULTI_BLANK_LINES_REGEX = Regex("\\n{3,}")

    data class ReleaseInfo(
        val tagName: String,
        val versionName: String,
        val releaseNotes: String,
        val downloadUrl: String,
        val releasePageUrl: String,
        val apkAssetName: String,
        val apkSizeBytes: Long
    )

    sealed interface CheckResult {
        data class Available(val release: ReleaseInfo) : CheckResult
        data class UpToDate(val latestVersion: String) : CheckResult
        object NotConfigured : CheckResult
        data class Error(val message: String) : CheckResult
    }

    /**
     * Validates that [repoSlug] is a real `owner/repo` slug and not a build placeholder.
     */
    fun isValidRepoSlug(repoSlug: String?): Boolean {
        val clean = repoSlug?.trim().orEmpty()
        if (clean.isEmpty()) return false
        val upper = clean.uppercase()
        if (upper.contains("DEFAULT_VALUE") || upper.contains("PLACEHOLDER") || upper.contains("YOUR_")) {
            return false
        }
        return REPO_SLUG_REGEX.matches(clean)
    }

    /**
     * Normalizes a GitHub release tag or version string (strips leading `v`/`V`, trims whitespace).
     */
    fun normalizeVersion(raw: String): String {
        return raw.trim().removePrefix("v").removePrefix("V").trim()
    }

    /**
     * Compares two SemVer-style version strings (e.g. `1.3.1` vs `1.3.0`, `v1.4.0` vs `1.3.1-beta1`).
     *
     * Rules:
     * - Leading `v`/`V` is ignored.
     * - Build metadata after `+` is ignored.
     * - Numeric core segments (`major.minor.patch...`) are compared numerically.
     * - A stable release (`1.3.1`) is considered newer than a pre-release (`1.3.1-rc1`).
     *
     * @return positive if [v1] > [v2], negative if [v1] < [v2], 0 if equal.
     */
    fun compareSemVer(v1: String, v2: String): Int {
        val clean1 = normalizeVersion(v1).substringBefore('+')
        val clean2 = normalizeVersion(v2).substringBefore('+')

        val core1 = clean1.substringBefore('-')
        val core2 = clean2.substringBefore('-')
        val pre1 = clean1.substringAfter('-', "")
        val pre2 = clean2.substringAfter('-', "")

        val parts1 = core1.split('.').map { it.toIntOrNull() ?: 0 }
        val parts2 = core2.split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(parts1.size, parts2.size)
        for (i in 0 until maxLen) {
            val a = parts1.getOrElse(i) { 0 }
            val b = parts2.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }

        // Core segments equal — compare pre-release identifiers (stable > pre-release)
        if (pre1.isEmpty() && pre2.isEmpty()) return 0
        if (pre1.isEmpty()) return 1
        if (pre2.isEmpty()) return -1
        return pre1.compareTo(pre2, ignoreCase = true)
    }

    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val normalizedRemote = normalizeVersion(remoteTag)
        val normalizedCurrent = normalizeVersion(currentVersion)
        if (normalizedRemote.isEmpty() || normalizedCurrent.isEmpty()) return false
        return compareSemVer(normalizedRemote, normalizedCurrent) > 0
    }

    /**
     * Parses a GitHub `/releases/latest` JSON payload and compares it against [currentVersion].
     */
    fun parseReleaseJson(jsonText: String, currentVersion: String): CheckResult {
        return try {
            val root = JSONObject(jsonText)
            if (root.optBoolean("draft", false)) {
                return CheckResult.UpToDate(normalizeVersion(currentVersion))
            }

            val tagName = root.optString("tag_name", "").trim()
            if (tagName.isEmpty()) {
                return CheckResult.Error("GitHub вернул релиз без номера версии.")
            }

            val remoteVersion = normalizeVersion(tagName)
            if (!isNewerVersion(tagName, currentVersion)) {
                return CheckResult.UpToDate(remoteVersion)
            }

            val htmlUrl = root.optString("html_url", "").trim()
            val assets = root.optJSONArray("assets") ?: JSONArray()
            val selectedApk = pickBestApkAsset(assets)

            val downloadUrl = selectedApk?.downloadUrl
                ?.takeIf { it.startsWith("https://") }
                ?: htmlUrl.takeIf { it.startsWith("https://") }
                ?: return CheckResult.Error("В релизе нет безопасной HTTPS-ссылки для скачивания.")

            val notes = formatReleaseNotes(root.optString("body", ""))

            CheckResult.Available(
                ReleaseInfo(
                    tagName = tagName,
                    versionName = remoteVersion,
                    releaseNotes = notes,
                    downloadUrl = downloadUrl,
                    releasePageUrl = htmlUrl.ifEmpty { downloadUrl },
                    apkAssetName = selectedApk?.name.orEmpty(),
                    apkSizeBytes = selectedApk?.sizeBytes ?: 0L
                )
            )
        } catch (e: Exception) {
            CheckResult.Error("Не удалось разобрать ответ GitHub: ${e.message ?: "некорректный JSON"}")
        }
    }

    /**
     * Queries GitHub Releases API on [Dispatchers.IO].
     */
    suspend fun checkLatestRelease(
        repoSlug: String = BuildConfig.GITHUB_REPO,
        currentVersion: String = BuildConfig.VERSION_NAME
    ): CheckResult = withContext(Dispatchers.IO) {
        if (!isValidRepoSlug(repoSlug)) {
            return@withContext CheckResult.NotConfigured
        }

        val cleanRepo = repoSlug.trim()
        val endpoint = "https://api.github.com/repos/$cleanRepo/releases/latest"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "vlessok/$currentVersion (Android)")
            }

            val code = conn.responseCode
            when (code) {
                HttpURLConnection.HTTP_OK -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    parseReleaseJson(body, currentVersion)
                }
                HttpURLConnection.HTTP_NOT_FOUND -> {
                    CheckResult.UpToDate(normalizeVersion(currentVersion))
                }
                HttpURLConnection.HTTP_FORBIDDEN, 429 -> {
                    CheckResult.Error("Превышен лимит запросов GitHub API. Попробуйте позже.")
                }
                else -> {
                    CheckResult.Error("GitHub API ответил кодом $code.")
                }
            }
        } catch (e: Exception) {
            CheckResult.Error("Нет связи с GitHub (${e.javaClass.simpleName}). Проверьте интернет или VPN.")
        } finally {
            conn?.disconnect()
        }
    }

    private data class ApkAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long
    )

    private fun pickBestApkAsset(assets: JSONArray): ApkAsset? {
        val candidates = mutableListOf<ApkAsset>()
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name", "").trim()
            val url = item.optString("browser_download_url", "").trim()
            val size = item.optLong("size", 0L).coerceAtLeast(0L)
            if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) {
                candidates.add(ApkAsset(name = name, downloadUrl = url, sizeBytes = size))
            }
        }
        if (candidates.isEmpty()) return null

        // Prefer universal release APK, then any release APK, then first APK
        return candidates.firstOrNull {
            val lower = it.name.lowercase()
            lower.contains("universal") && lower.contains("release")
        } ?: candidates.firstOrNull {
            it.name.lowercase().contains("universal")
        } ?: candidates.firstOrNull {
            it.name.lowercase().contains("release")
        } ?: candidates.first()
    }

    private fun formatReleaseNotes(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        val cleaned = trimmed
            .replace("\r\n", "\n")
            .lineSequence()
            .map { line ->
                line.trim()
                    .replace(RELEASE_NOTES_CLEANUP_REGEX, "")
                    .trim()
            }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .replace(MULTI_BLANK_LINES_REGEX, "\n\n")
        return if (cleaned.length <= MAX_NOTES_LENGTH) {
            cleaned
        } else {
            cleaned.take(MAX_NOTES_LENGTH - 1).trimEnd() + "…"
        }
    }
}
