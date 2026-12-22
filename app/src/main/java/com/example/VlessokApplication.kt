package com.example

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import com.example.log.VpnLogger
import com.example.telemetry.AppTelemetry
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Application entry point ensuring persistent action/diagnostic logging,
 * Yandex AppMetrica telemetry, and crash capture are active from process startup
 * across UI, VPN Service, Tile, and BootReceiver.
 */
class VlessokApplication : Application() {

    companion object {
        const val PREFS_NAME = "vlessok_prefs"
        const val KEY_LAST_CRASH_TRACE = "last_crash_trace"

        @Volatile
        private var crashHandlerInstalled = false
    }

    override fun onCreate() {
        super.onCreate()
        if (!isMainProcess()) return
        AppTelemetry.init(this)
        VpnLogger.onLogRecorded = { line -> AppTelemetry.recordLogLine(line) }
        VpnLogger.init(applicationContext)
        installCrashHandlerOnce()
    }

    private fun isMainProcess(): Boolean {
        val currentProcess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            val pid = Process.myPid()
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName
        }
        return currentProcess.isNullOrEmpty() || currentProcess == packageName
    }

    private fun installCrashHandlerOnce() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true

        val originalHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e("VLESSOK_FATAL", "CRASH in ${thread.name}: ${throwable.message}", throwable)
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            val trace = sw.toString()

            try {
                VpnLogger.logCrashTrace(trace)
            } catch (_: Throwable) {
            }

            try {
                AppTelemetry.onFatalCrash(
                    threadName = thread.name,
                    throwable = throwable,
                    recentLogs = VpnLogger.logsFlow.value
                )
            } catch (_: Throwable) {
            }

            try {
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_CRASH_TRACE, trace)
                    .commit()
            } catch (_: Throwable) {
            }

            if (originalHandler != null) {
                originalHandler.uncaughtException(thread, throwable)
            } else {
                kotlin.system.exitProcess(1)
            }
        }
    }
}
