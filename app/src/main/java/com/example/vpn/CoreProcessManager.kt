package com.example.vpn

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.example.BuildConfig
import com.example.log.VpnLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Manages the lifecycle of native proxy core binaries (Xray-core / sing-box):
 * locating binaries, preparing Xray geo assets, querying versions with timeouts,
 * waiting for local SOCKS5 readiness, streaming output logs, and clean shutdown.
 */
internal class CoreProcessManager(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "CoreProcessManager"
        private const val VERSION_TIMEOUT_MS = 1500L
        private const val DESTROY_WAIT_MS = 350L
    }

    @Volatile
    private var process: Process? = null
    private var logReaderJob: Job? = null

    val isRunning: Boolean
        get() = process?.isAlive == true

    fun hasProcess(): Boolean = process != null

    fun locateCoreBinary(useXray: Boolean): File? {
        val libName = if (useXray) "libxray.so" else "libsing-box.so"
        val nativeLibFile = File(context.applicationInfo.nativeLibraryDir, libName)
        if (nativeLibFile.exists()) {
            VpnLogger.logAction("Ядро", "Найдена библиотека: ${nativeLibFile.name} (${nativeLibFile.length()} байт)")
            return nativeLibFile
        }

        val fallbackName = if (useXray) "bin/xray" else "bin/sing-box"
        val fallbackFile = File(context.filesDir, fallbackName)
        if (fallbackFile.exists()) {
            runCatching { fallbackFile.setExecutable(true, false) }
            VpnLogger.logAction("Ядро", "Найден резервный бинарник: ${fallbackFile.name}")
            return fallbackFile
        }

        VpnLogger.logError("Ядро", "Файл $libName не найден в ${context.applicationInfo.nativeLibraryDir}")
        return null
    }

    fun prepareXrayGeoAssets(): File? {
        return try {
            val targetDir = File(context.filesDir, "xray_assets")
            if (!targetDir.exists()) targetDir.mkdirs()

            val apkStamp = try {
                val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(context.packageName, 0)
                }
                "${BuildConfig.VERSION_CODE}:${pkgInfo.lastUpdateTime}"
            } catch (_: Exception) {
                "${BuildConfig.VERSION_CODE}"
            }
            val stampFile = File(targetDir, ".asset_stamp")
            val isStampFresh = stampFile.exists() && stampFile.readText().trim() == apkStamp

            val assetNames = listOf("geoip.dat", "geosite.dat")
            var extractedAny = false
            for (name in assetNames) {
                val outFile = File(targetDir, name)
                if (!isStampFresh || !outFile.exists() || outFile.length() == 0L) {
                    try {
                        context.assets.open(name).use { input ->
                            FileOutputStream(outFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                        extractedAny = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Asset $name not found in APK assets: ${e.message}")
                    }
                }
            }
            if (!isStampFresh && extractedAny) {
                stampFile.writeText(apkStamp)
            }
            targetDir
        } catch (e: Exception) {
            Log.w(TAG, "Failed preparing Xray geo assets: ${e.message}")
            null
        }
    }

    fun queryVersion(binary: File, useXray: Boolean): String {
        val fallback = if (useXray) "Xray-core" else "sing-box"
        var proc: Process? = null
        return try {
            proc = ProcessBuilder(binary.absolutePath, "version")
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(VERSION_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return fallback
            }
            val line = proc.inputStream.bufferedReader().use { it.readLine()?.trim() }
            if (!line.isNullOrEmpty()) line else fallback
        } catch (_: Exception) {
            fallback
        } finally {
            try {
                if (proc?.isAlive == true) proc.destroyForcibly()
            } catch (_: Exception) {
            }
        }
    }

    fun start(
        binary: File,
        configFile: File,
        coreName: String,
        xrayAssetDir: File?,
        onPidResolved: (Int) -> Unit,
        onOutputLine: (String) -> Unit,
        onUnexpectedExit: (exitCode: Int) -> Unit
    ): Boolean {
        stop()
        return try {
            if (binary.absolutePath.contains("files/bin")) {
                runCatching {
                    binary.setExecutable(true, false)
                    Runtime.getRuntime().exec(arrayOf("chmod", "755", binary.absolutePath)).waitFor()
                }
                if (!binary.canExecute()) {
                    VpnLogger.logError("Ядро", "Нет прав на выполнение ${binary.absolutePath}")
                    return false
                }
            }

            val pb = ProcessBuilder(
                binary.absolutePath,
                "run",
                "-c",
                configFile.absolutePath
            ).redirectErrorStream(true)

            if (xrayAssetDir != null) {
                pb.environment()["XRAY_LOCATION_ASSET"] = xrayAssetDir.absolutePath
            }

            val proc = pb.start()
            process = proc

            val pidVal = extractPid(proc)
            onPidResolved(pidVal)
            VpnLogger.logAction("Ядро", "Процесс $coreName запущен (PID $pidVal)")

            logReaderJob = scope.launch {
                try {
                    proc.inputStream.bufferedReader().use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val cleanLine = VlessVpnService.stripAnsiCodes(line ?: "")
                            if (cleanLine.isNotEmpty()) {
                                onOutputLine(cleanLine)
                            }
                        }
                    }
                    val exitCode = proc.waitFor()
                    VpnLogger.logAction("Ядро", "$coreName завершился с кодом $exitCode")
                    onUnexpectedExit(exitCode)
                } catch (e: Exception) {
                    Log.d(TAG, "Log reader finished: ${e.message}")
                }
            }
            true
        } catch (e: Exception) {
            VpnLogger.logError("Ядро", "Ошибка запуска $coreName", e)
            false
        }
    }

    suspend fun waitForLocalProxyReady(port: Int, timeoutMs: Long = 3500L): Boolean {
        val proc = process ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 150)
                    return true
                }
            } catch (_: Exception) {
                delay(100)
            }
        }
        return false
    }

    fun stop() {
        logReaderJob?.cancel()
        logReaderJob = null
        val proc = process ?: return
        process = null
        try {
            proc.destroy()
            val exited = proc.waitFor(DESTROY_WAIT_MS, TimeUnit.MILLISECONDS)
            if (!exited && proc.isAlive) {
                proc.destroyForcibly()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error destroying core process: ${e.message}")
            runCatching {
                if (proc.isAlive) proc.destroyForcibly()
            }
        }
    }

    private fun extractPid(proc: Process): Int {
        return try {
            val method = proc.javaClass.getMethod("getPid")
            method.invoke(proc) as? Int ?: -1
        } catch (_: Exception) {
            try {
                val field = proc.javaClass.getDeclaredField("pid")
                field.isAccessible = true
                field.getInt(proc)
            } catch (_: Exception) {
                -1
            }
        }
    }
}
