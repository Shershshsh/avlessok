package com.example.log

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileWriter
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Thread-safe in-memory ring buffer logger with optional rotating persistent file logging
 * and diagnostic report export.
 */
object VpnLogger {
    private const val TAG = "vlessok_log"
    private const val MAX_LOGS = 500
    private const val MAX_LOG_FILE_BYTES = 1_500_000L
    private const val LOG_DIR_NAME = "logs"
    private const val LOG_FILE_NAME = "vlessok_session.log"
    private const val PREV_LOG_FILE_NAME = "vlessok_session.prev.log"
    private const val EXPORT_DIR_NAME = "exports"

    private val lock = Any()
    private val logList = ArrayDeque<String>(MAX_LOGS)
    private val _logsFlow = MutableStateFlow<List<String>>(emptyList())
    val logsFlow: StateFlow<List<String>> = _logsFlow.asStateFlow()

    private val _logSizeBytes = MutableStateFlow(0L)
    val logSizeBytes: StateFlow<Long> = _logSizeBytes.asStateFlow()

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var prevLogFile: File? = null

    @Volatile
    private var initialized = false

    @Volatile
    var onLogRecorded: ((String) -> Unit)? = null

    private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val fullDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val fileStampFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

    fun init(context: Context) {
        synchronized(lock) {
            val logsDir = File(context.filesDir, LOG_DIR_NAME)
            if (initialized && logFile?.parentFile == logsDir) return
            try {
                logsDir.mkdirs()
                val current = File(logsDir, LOG_FILE_NAME)
                val prev = File(logsDir, PREV_LOG_FILE_NAME)
                logFile = current
                prevLogFile = prev

                if (current.exists() && logList.isEmpty()) {
                    val tailLines = readLastLines(current, 150)
                    for (line in tailLines) {
                        if (logList.size >= MAX_LOGS) logList.removeFirst()
                        logList.addLast(line)
                    }
                    _logsFlow.value = logList.toList()
                }
                _logSizeBytes.value = (if (current.exists()) current.length() else 0L) +
                    (if (prev.exists()) prev.length() else 0L)
                initialized = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to initialize persistent logger: ${e.message}")
            }
        }
        logSessionHeader(context)
    }

    private fun logSessionHeader(context: Context) {
        val versionName = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
        val abis = Build.SUPPORTED_ABIS.joinToString(",")
        logAction(
            "Система",
            "=== Сессия vlessok v$versionName | ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | ABI: $abis ==="
        )
    }

    fun logAction(category: String, message: String) {
        log("[$category] $message")
    }

    fun logError(category: String, message: String, throwable: Throwable? = null) {
        val suffix = if (throwable != null) {
            " | ${throwable.javaClass.simpleName}: ${throwable.message}"
        } else {
            ""
        }
        log("ОШИБКА [$category] $message$suffix")
    }

    fun log(message: String) {
        val uiTimestamp = LocalTime.now().format(timeFormatter)
        val fileTimestamp = LocalDateTime.now().format(fullDateFormatter)
        val formattedLine = "[$uiTimestamp] $message"
        val fileLine = "[$fileTimestamp] $message"

        synchronized(lock) {
            if (logList.size >= MAX_LOGS) {
                logList.removeFirst()
            }
            logList.addLast(formattedLine)
            _logsFlow.value = logList.toList()
            appendLineToFileLocked(fileLine)
        }
        onLogRecorded?.invoke(formattedLine)
    }

    fun logCrashTrace(trace: String) {
        val stamp = LocalDateTime.now().format(fullDateFormatter)
        synchronized(lock) {
            appendLineToFileLocked("[$stamp] === FATAL CRASH TRACE ===")
            trace.lineSequence().forEach { line ->
                appendLineToFileLocked("[$stamp]   $line")
            }
            appendLineToFileLocked("[$stamp] === END CRASH TRACE ===")
        }
    }

    private fun appendLineToFileLocked(line: String) {
        val target = logFile ?: return
        try {
            if (target.exists() && target.length() >= MAX_LOG_FILE_BYTES) {
                val backup = prevLogFile
                if (backup != null) {
                    if (backup.exists()) backup.delete()
                    target.renameTo(backup)
                } else {
                    target.writeText("")
                }
            }
            FileWriter(target, true).use { fw ->
                fw.append(line).append('\n')
            }
            val prevLen = prevLogFile?.takeIf { it.exists() }?.length() ?: 0L
            _logSizeBytes.value = target.length() + prevLen
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write log file: ${e.message}")
        }
    }

    fun clear() {
        synchronized(lock) {
            logList.clear()
            _logsFlow.value = emptyList()
            try {
                logFile?.takeIf { it.exists() }?.writeText("")
                prevLogFile?.takeIf { it.exists() }?.delete()
                _logSizeBytes.value = 0L
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear log files: ${e.message}")
            }
        }
    }

    fun readPersistedLogText(): String {
        synchronized(lock) {
            val sb = StringBuilder()
            try {
                prevLogFile?.takeIf { it.exists() && it.length() > 0L }?.let { prev ->
                    sb.append(prev.readText())
                    if (!sb.endsWith("\n")) sb.append('\n')
                }
                logFile?.takeIf { it.exists() && it.length() > 0L }?.let { cur ->
                    sb.append(cur.readText())
                }
            } catch (e: Exception) {
                sb.append("Ошибка чтения файла лога: ${e.message}\n")
            }
            if (sb.isEmpty() && logList.isNotEmpty()) {
                sb.append(logList.joinToString("\n"))
            }
            return sb.toString()
        }
    }

    private fun maskToken(raw: String): String {
        return when {
            raw.length >= 10 -> "${raw.take(4)}****${raw.takeLast(4)}"
            raw.length >= 5 -> "${raw.take(2)}****${raw.takeLast(1)}"
            else -> "****"
        }
    }

    fun redactSecrets(raw: String): String {
        if (raw.isBlank()) return raw

        // 1. Standard UUIDs
        var sanitized = raw.replace(
            Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")
        ) { match -> maskToken(match.value) }

        // 2. JSON fields holding sensitive proxy credentials/keys
        val sensitiveJsonFields = listOf(
            "public_key",
            "publicKey",
            "short_id",
            "shortId",
            "mldsa65Verify",
            "password",
            "obfsPassword",
            "encryption"
        )
        for (field in sensitiveJsonFields) {
            sanitized = sanitized.replace(
                Regex("""("$field"\s*:\s*")([^"]+)(")""")
            ) { mr ->
                val value = mr.groupValues[2]
                if (field == "encryption" && value.equals("none", ignoreCase = true)) {
                    mr.value
                } else {
                    "${mr.groupValues[1]}${maskToken(value)}${mr.groupValues[3]}"
                }
            }
        }

        // 3. Proxy URI credentials (vless://uuid@..., hysteria2://pass@..., hy2://pass@...)
        sanitized = sanitized.replace(
            Regex("""((?:vless|hysteria2|hy2)://)([^@\s/]+)(@)""", RegexOption.IGNORE_CASE)
        ) { mr ->
            "${mr.groupValues[1]}${maskToken(mr.groupValues[2])}${mr.groupValues[3]}"
        }

        // 4. Sensitive query params in URIs / subscription URLs
        sanitized = sanitized.replace(
            Regex("""([?&](?:pbk|pqv|sid|obfs-password|token|key|auth|secret)=)([^&\s#]+)""", RegexOption.IGNORE_CASE)
        ) { mr ->
            "${mr.groupValues[1]}${maskToken(mr.groupValues[2])}"
        }

        return sanitized
    }

    fun buildFullReportText(
        context: Context,
        diagnosticSections: List<Pair<String, String>> = emptyList()
    ): String {
        val nowStr = LocalDateTime.now().format(fullDateFormatter)
        val versionName = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
        val sb = StringBuilder()
        sb.appendLine("====================================================")
        sb.appendLine("ОТЧЁТ ДИАГНОСТИКИ И ЖУРНАЛ ИСПОЛЬЗОВАНИЯ VLESSOK")
        sb.appendLine("Версия: v$versionName")
        sb.appendLine("Создан: $nowStr")
        sb.appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        sb.appendLine("====================================================")
        sb.appendLine()

        for ((title, body) in diagnosticSections) {
            sb.appendLine("=== $title ===")
            sb.appendLine(redactSecrets(body.ifBlank { "Нет данных" }))
            sb.appendLine()
        }

        sb.appendLine("=== ХРОНОЛОГИЧЕСКИЙ ЖУРНАЛ ДЕЙСТВИЙ И ЯДРА ===")
        val persisted = readPersistedLogText()
        sb.appendLine(redactSecrets(persisted.ifBlank { "Записей пока нет." }))
        return sb.toString()
    }

    fun exportDiagnosticReportFile(
        context: Context,
        diagnosticSections: List<Pair<String, String>> = emptyList()
    ): File {
        val exportDir = File(context.cacheDir, EXPORT_DIR_NAME).apply { mkdirs() }
        exportDir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(4)
            ?.forEach { it.delete() }

        val stamp = LocalDateTime.now().format(fileStampFormatter)
        val outFile = File(exportDir, "vlessok_log_$stamp.txt")
        val content = buildFullReportText(context, diagnosticSections)
        outFile.writeText(content, Charsets.UTF_8)
        return outFile
    }

    fun createShareLogIntent(
        context: Context,
        diagnosticSections: List<Pair<String, String>> = emptyList()
    ): Intent {
        val file = exportDiagnosticReportFile(context, diagnosticSections)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "vlessok — журнал диагностики (${file.name})")
            putExtra(Intent.EXTRA_TEXT, "Диагностический отчёт vlessok (ключи и пароли автоматически скрыты).")
            clipData = android.content.ClipData.newRawUri("vlessok_log", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun readLastLines(file: File, maxLines: Int): List<String> {
        return try {
            val all = file.readLines(Charsets.UTF_8)
            if (all.size <= maxLines) all else all.takeLast(maxLines)
        } catch (_: Exception) {
            emptyList()
        }
    }
}
