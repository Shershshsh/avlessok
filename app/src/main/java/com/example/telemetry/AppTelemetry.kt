package com.example.telemetry

import android.app.Activity
import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.example.BuildConfig
import com.example.log.VpnLogger
import io.appmetrica.analytics.AppMetrica
import io.appmetrica.analytics.AppMetricaConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Centralized deep-debugging telemetry & crash-enrichment facade backed by Yandex AppMetrica.
 *
 * All payloads and diagnostic log batches pass through automatic secret/IP redaction before
 * transmission. When `BuildConfig.APPMETRICA_API_KEY` is blank or unset (e.g. local tests or
 * unconfigured builds), the facade runs cleanly as a no-op without throwing.
 */
object AppTelemetry {

    private const val TAG = "AppTelemetry"
    internal const val BATCH_FLUSH_THRESHOLD = 20
    internal const val MAX_BATCH_CHARS = 12_000
    internal const val MAX_LINE_CHARS = 380
    internal const val MAX_ERROR_LOG_TAIL = 50

    interface TelemetrySink {
        fun reportEvent(name: String, payloadJson: String)
        fun reportError(groupIdentifier: String, message: String, throwable: Throwable?)
        fun putEnvironment(key: String, value: String)
        fun flushBuffer()
    }

    private object AppMetricaSink : TelemetrySink {
        override fun reportEvent(name: String, payloadJson: String) {
            runCatching { AppMetrica.reportEvent(name, payloadJson) }
        }

        override fun reportError(groupIdentifier: String, message: String, throwable: Throwable?) {
            runCatching {
                if (throwable != null) {
                    AppMetrica.reportError(groupIdentifier, message, throwable)
                } else {
                    AppMetrica.reportError(groupIdentifier, message)
                }
            }
        }

        override fun putEnvironment(key: String, value: String) {
            runCatching {
                AppMetrica.putAppEnvironmentValue(key, value)
                AppMetrica.putErrorEnvironmentValue(key, value)
            }
        }

        override fun flushBuffer() {
            runCatching { AppMetrica.sendEventsBuffer() }
        }
    }

    private val initialized = AtomicBoolean(false)
    private val lifecycleRegistered = AtomicBoolean(false)
    private val logLock = Any()
    private val pendingLogLines = ArrayDeque<String>(BATCH_FLUSH_THRESHOLD * 2)
    private var pendingLogChars = 0

    @Volatile
    private var sink: TelemetrySink? = null

    @Volatile
    private var activeActivityCount = 0

    val isEnabled: Boolean
        get() = sink != null

    private val SERVER_IP_LOG_REGEX = Regex(
        """(IP сервера\s+)(\S+)(\s*->\s*)(\S+)""",
        RegexOption.IGNORE_CASE
    )
    private val EXIT_IP_LOG_REGEX = Regex(
        """(Внешний IP:\s*)([0-9a-fA-F.:]+)""",
        RegexOption.IGNORE_CASE
    )
    private val LOCAL_DNS_LOG_REGEX = Regex(
        """(Локальный DNS:\s*)([0-9a-fA-F.:]+)""",
        RegexOption.IGNORE_CASE
    )
    private val IPV4_LITERAL_REGEX = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")

    private val CORE_NOISE_PATTERNS = listOf(
        "accepted tcp:",
        "accepted udp:",
        "inbound/mixed",
        "inbound/socks",
        "outbound/direct",
        "outbound/vless",
        "outbound/hysteria2",
        "connection to ",
        "dialing "
    )

    private val CORE_HIGH_SIGNAL_PATTERNS = listOf(
        "error",
        "fatal",
        "warn",
        "failed",
        "reject",
        "timeout",
        "eof",
        "invalid",
        "reality",
        "handshake",
        "dns",
        "started",
        "listening",
        "sing-box",
        "xray",
        "panic",
        "broken pipe",
        "reset by peer",
        "refused",
        "certificate",
        "tls",
        "quic",
        "xhttp",
        "splithttp"
    )

    fun init(application: Application, apiKeyOverride: String? = null) {
        if (!initialized.compareAndSet(false, true)) return

        val rawKey = (apiKeyOverride ?: BuildConfig.APPMETRICA_API_KEY).trim()
        if (!isValidApiKey(rawKey)) {
            Log.i(TAG, "APPMETRICA_API_KEY not configured; running telemetry in local no-op mode.")
            return
        }

        try {
            // Repair any half-initialized or corrupted AppMetrica cache DBs missing `binary_data`
            // (never touches the app's own `vpn_client_database` Room database).
            repairCorruptedAppMetricaDbsIfNeeded(application.applicationContext)

            val config = AppMetricaConfig.newConfigBuilder(rawKey)
                .withAppVersion(BuildConfig.VERSION_NAME)
                .withCrashReporting(true)
                .withNativeCrashReporting(true)
                .withAnrMonitoring(true)
                .withAnrMonitoringTimeout(5)
                .withSessionsAutoTrackingEnabled(true)
                .withLocationTracking(false)
                .withRevenueAutoTrackingEnabled(false)
                .build()

            AppMetrica.activate(application.applicationContext, config)
            AppMetrica.enableActivityAutoTracking(application)
            sink = AppMetricaSink

            populateStaticEnvironment()
            registerLifecycleFlush(application)
            Log.i(TAG, "Yandex AppMetrica initialized (v${BuildConfig.VERSION_NAME})")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize Yandex AppMetrica: ${t.message}")
            sink = null
        }
    }

    private val APPMETRICA_BINARY_DATA_DBS = setOf(
        "service_main.db",
        "auto_inapp.db",
        "metrica_data.db",
        "metrica_aip.db"
    )

    private val APPMETRICA_PREFS_ONLY_DBS = setOf(
        "client.db",
        "metrica_client_data.db"
    )

    /**
     * Inspects existing AppMetrica-internal SQLite cache files via `sqlite_master` (which never
     * emits `SQLiteLog: no such table`). If an AppMetrica cache DB exists on disk from a partial
     * init, interrupted upgrade, or backup restore and is corrupted or missing its required table
     * (`binary_data` for service/inapp DBs, or any user table for client DBs), deletes that cache
     * DB + WAL/SHM/journal sidecars so AppMetrica recreates it cleanly.
     *
     * User data (`vpn_client_database`) is strictly untouched.
     */
    internal fun repairCorruptedAppMetricaDbsIfNeeded(context: Context): Int {
        val candidateFiles = linkedSetOf<File>()
        runCatching { context.noBackupFilesDir }.getOrNull()?.let { noBackup ->
            val appMetricaRoot = File(noBackup, "appmetrica")
            if (appMetricaRoot.exists() && appMetricaRoot.isDirectory) {
                appMetricaRoot.walkTopDown().maxDepth(4).filter { it.isFile }.forEach {
                    candidateFiles.add(it)
                }
            }
            noBackup.listFiles()?.filter { it.isFile }?.forEach { candidateFiles.add(it) }
        }
        runCatching { context.getDatabasePath("vpn_client_database").parentFile }.getOrNull()?.let { dbDir ->
            dbDir.listFiles()?.filter { it.isFile }?.forEach { candidateFiles.add(it) }
        }

        var repairedCount = 0
        for (file in candidateFiles) {
            val name = file.name
            val requireBinaryData = when (name) {
                in APPMETRICA_BINARY_DATA_DBS -> true
                in APPMETRICA_PREFS_ONLY_DBS -> false
                else -> continue // Never touch vpn_client_database or any other file
            }

            if (isAppMetricaDbInvalid(file, requireBinaryData)) {
                deleteSqliteFileWithSidecars(file)
                repairedCount++
                Log.w(TAG, "Removed incomplete/corrupted AppMetrica cache DB: ${file.name}")
            }
        }
        return repairedCount
    }

    private fun isAppMetricaDbInvalid(dbFile: File, requireBinaryData: Boolean): Boolean {
        if (!dbFile.exists() || dbFile.length() == 0L) return true
        var db: SQLiteDatabase? = null
        return try {
            db = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            if (requireBinaryData) {
                db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'binary_data' LIMIT 1",
                    null
                ).use { cursor ->
                    !cursor.moveToFirst()
                }
            } else {
                db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT IN ('android_metadata', 'sqlite_sequence') LIMIT 1",
                    null
                ).use { cursor ->
                    !cursor.moveToFirst()
                }
            }
        } catch (_: Throwable) {
            true
        } finally {
            runCatching { db?.close() }
        }
    }

    private fun deleteSqliteFileWithSidecars(dbFile: File) {
        val parent = dbFile.parentFile ?: return
        val base = dbFile.name
        listOf(base, "$base-wal", "$base-shm", "$base-journal").forEach { candidate ->
            runCatching {
                val f = File(parent, candidate)
                if (f.exists()) f.delete()
            }
        }
    }

    internal fun isValidApiKey(key: String): Boolean {
        val clean = key.trim()
        if (clean.length < 16) return false
        val upper = clean.uppercase()
        return upper != "PLACEHOLDER" &&
            !upper.startsWith("YOUR_") &&
            !upper.contains("DEFAULT_VALUE") &&
            !upper.contains("INSERT_") &&
            !upper.contains("CHANGEME")
    }

    internal fun installTestSink(testSink: TelemetrySink?) {
        sink = testSink
        synchronized(logLock) {
            pendingLogLines.clear()
            pendingLogChars = 0
        }
    }

    internal fun resetForTest() {
        sink = null
        initialized.set(false)
        synchronized(logLock) {
            pendingLogLines.clear()
            pendingLogChars = 0
        }
    }

    private fun populateStaticEnvironment() {
        setEnv("app_version", BuildConfig.VERSION_NAME)
        setEnv("version_code", BuildConfig.VERSION_CODE.toString())
        setEnv("build_type", BuildConfig.BUILD_TYPE)
        setEnv("android_release", Build.VERSION.RELEASE ?: "unknown")
        setEnv("android_sdk", Build.VERSION.SDK_INT.toString())
        setEnv("device_manufacturer", Build.MANUFACTURER ?: "unknown")
        setEnv("device_model", Build.MODEL ?: "unknown")
        setEnv("device_abis", Build.SUPPORTED_ABIS.joinToString(","))
    }

    private fun registerLifecycleFlush(application: Application) {
        if (!lifecycleRegistered.compareAndSet(false, true)) return
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                activeActivityCount++
            }

            override fun onActivityStopped(activity: Activity) {
                activeActivityCount = (activeActivityCount - 1).coerceAtLeast(0)
                if (activeActivityCount == 0 && !activity.isChangingConfigurations) {
                    flushLogBuffer(trigger = "app_background")
                    sink?.flushBuffer()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    fun setEnv(key: String, value: String) {
        val activeSink = sink ?: return
        val cleanKey = key.trim().take(64)
        if (cleanKey.isEmpty()) return
        val cleanVal = sanitizeTelemetryText(value).take(256)
        activeSink.putEnvironment(cleanKey, cleanVal)
    }

    fun updateVpnEnvironment(
        state: String? = null,
        routingMode: String? = null,
        coreEngine: String? = null,
        protocol: String? = null,
        selectedAppsCount: Int? = null,
        activeMtu: Int? = null,
        lastError: String? = null
    ) {
        state?.let { setEnv("vpn_state", it) }
        routingMode?.let { setEnv("routing_mode", it) }
        coreEngine?.let { setEnv("core_engine", it) }
        protocol?.let { setEnv("profile_protocol", it) }
        selectedAppsCount?.let { setEnv("selected_apps_count", it.toString()) }
        activeMtu?.let { setEnv("active_mtu", it.toString()) }
        lastError?.let { setEnv("last_error", it.ifBlank { "none" }) }
    }

    fun trackEvent(eventName: String, params: Map<String, Any?> = emptyMap()) {
        val activeSink = sink ?: return
        val json = buildSanitizedJson(params)
        activeSink.reportEvent(eventName, json.toString())
    }

    fun trackScreen(screenName: String, extras: Map<String, Any?> = emptyMap()) {
        val params = LinkedHashMap<String, Any?>(extras.size + 1)
        params["screen"] = screenName
        params.putAll(extras)
        trackEvent("screen_view", params)
    }

    fun trackError(
        groupId: String,
        message: String,
        throwable: Throwable? = null,
        extras: Map<String, Any?> = emptyMap(),
        recentLogs: List<String> = emptyList()
    ) {
        val activeSink = sink ?: return
        val cleanMsg = sanitizeTelemetryText(message).take(600)
        setEnv("last_error", cleanMsg.take(200))

        val payload = LinkedHashMap<String, Any?>(extras)
        payload["error_group"] = groupId
        payload["message"] = cleanMsg
        if (throwable != null) {
            payload["exception_class"] = throwable.javaClass.name
            payload["exception_msg"] = sanitizeTelemetryText(throwable.message.orEmpty()).take(400)
        }
        val tail = (if (recentLogs.isNotEmpty()) recentLogs else VpnLogger.logsFlow.value)
            .takeLast(MAX_ERROR_LOG_TAIL)
            .map { sanitizeTelemetryText(it).take(MAX_LINE_CHARS) }
        if (tail.isNotEmpty()) {
            payload["log_tail"] = tail.joinToString("\n").take(MAX_BATCH_CHARS)
        }

        activeSink.reportEvent("diagnostic_error", buildSanitizedJson(payload).toString())
        activeSink.reportError(groupId, cleanMsg, throwable)
        flushLogBuffer(trigger = "error:$groupId")
        activeSink.flushBuffer()
    }

    fun onFatalCrash(threadName: String, throwable: Throwable, recentLogs: List<String>) {
        val activeSink = sink ?: return
        runCatching {
            setEnv("crash_thread", threadName)
            setEnv("crash_type", throwable.javaClass.simpleName)
            val tail = recentLogs.takeLast(MAX_ERROR_LOG_TAIL)
                .map { sanitizeTelemetryText(it).take(MAX_LINE_CHARS) }
            if (tail.isNotEmpty()) {
                setEnv("crash_log_tail", tail.takeLast(12).joinToString(" | ").take(256))
            }
            val payload = mapOf(
                "thread" to threadName,
                "exception" to throwable.javaClass.name,
                "message" to sanitizeTelemetryText(throwable.message.orEmpty()).take(400),
                "log_tail" to tail.joinToString("\n").take(MAX_BATCH_CHARS)
            )
            activeSink.reportEvent("fatal_crash_context", buildSanitizedJson(payload).toString())
            flushLogBuffer(trigger = "fatal_crash")
            activeSink.flushBuffer()
        }
    }

    /**
     * Ingests a raw line from [VpnLogger], drops repetitive connection noise, sanitizes secrets
     * and raw IP literals, and flushes compact batches to AppMetrica.
     */
    fun recordLogLine(rawLine: String) {
        if (sink == null) return
        if (!shouldForwardLogLine(rawLine)) return

        val cleanLine = sanitizeTelemetryText(rawLine).take(MAX_LINE_CHARS)
        if (cleanLine.isBlank()) return

        val isUrgentError = cleanLine.contains("ОШИБКА", ignoreCase = true) ||
            cleanLine.contains("[HevTunnel]", ignoreCase = true) ||
            cleanLine.contains("FATAL", ignoreCase = true) ||
            cleanLine.contains("REALITY:", ignoreCase = true)

        var batchToSend: List<String>? = null
        var flushTrigger = "threshold"

        synchronized(logLock) {
            pendingLogLines.addLast(cleanLine)
            pendingLogChars += cleanLine.length + 1
            if (isUrgentError) {
                flushTrigger = "urgent_error"
                batchToSend = drainLocked()
            } else if (pendingLogLines.size >= BATCH_FLUSH_THRESHOLD || pendingLogChars >= MAX_BATCH_CHARS) {
                batchToSend = drainLocked()
            }
        }

        if (batchToSend != null) {
            sendLogBatch(batchToSend!!, flushTrigger)
        }
    }

    fun flushLogBuffer(trigger: String = "manual") {
        val activeSink = sink ?: return
        val lines = synchronized(logLock) {
            if (pendingLogLines.isEmpty()) return
            drainLocked()
        }
        sendLogBatch(lines, trigger)
        if (trigger != "threshold") {
            activeSink.flushBuffer()
        }
    }

    private fun drainLocked(): List<String> {
        val copy = pendingLogLines.toList()
        pendingLogLines.clear()
        pendingLogChars = 0
        return copy
    }

    private fun sendLogBatch(lines: List<String>, trigger: String) {
        val activeSink = sink ?: return
        if (lines.isEmpty()) return
        val joined = buildString {
            for (line in lines) {
                if (length + line.length + 1 > MAX_BATCH_CHARS) break
                if (isNotEmpty()) append('\n')
                append(line)
            }
        }
        val payload = JSONObject().apply {
            put("trigger", trigger)
            put("line_count", lines.size)
            put("lines", joined)
        }
        activeSink.reportEvent("diagnostic_log_batch", payload.toString())
    }

    internal fun shouldForwardLogLine(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return false

        // Always keep core high-signal or non-core structured logs
        if (!trimmed.contains("[Core]")) {
            return true
        }

        val lower = trimmed.lowercase()
        if (CORE_HIGH_SIGNAL_PATTERNS.any { lower.contains(it) }) {
            return true
        }
        if (CORE_NOISE_PATTERNS.any { lower.contains(it) }) {
            return false
        }
        return true
    }

    /**
     * Masks VPN credentials/keys via [VpnLogger.redactSecrets] AND strips raw server/client IPs
     * so private infrastructure and personal IPs never appear in cloud telemetry dashboards.
     */
    internal fun sanitizeTelemetryText(raw: String): String {
        if (raw.isBlank()) return raw
        var out = VpnLogger.redactSecrets(raw)
        out = SERVER_IP_LOG_REGEX.replace(out) { mr ->
            "${mr.groupValues[1]}<host>${mr.groupValues[3]}<ip>"
        }
        out = EXIT_IP_LOG_REGEX.replace(out) { mr ->
            "${mr.groupValues[1]}<redacted_ip>"
        }
        out = LOCAL_DNS_LOG_REGEX.replace(out) { mr ->
            "${mr.groupValues[1]}<local_dns>"
        }
        out = IPV4_LITERAL_REGEX.replace(out) { match ->
            val ip = match.value
            // Preserve non-identifying loopback, TUN subnet, and well-known public resolvers
            if (ip == "127.0.0.1" || ip == "172.19.0.1" || ip == "1.1.1.1" || ip == "8.8.8.8") {
                ip
            } else {
                "<ip>"
            }
        }
        return out
    }

    private fun buildSanitizedJson(params: Map<String, Any?>): JSONObject {
        val obj = JSONObject()
        for ((key, value) in params) {
            if (value == null) continue
            when (value) {
                is Boolean, is Int, is Long, is Double, is Float -> obj.put(key, value)
                is Collection<*> -> {
                    val arr = JSONArray()
                    value.take(50).forEach { item ->
                        if (item != null) {
                            arr.put(sanitizeTelemetryText(item.toString()).take(200))
                        }
                    }
                    obj.put(key, arr)
                }
                else -> obj.put(key, sanitizeTelemetryText(value.toString()).take(MAX_BATCH_CHARS))
            }
        }
        return obj
    }
}
