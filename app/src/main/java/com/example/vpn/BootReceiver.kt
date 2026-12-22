package com.example.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import com.example.BuildConfig
import com.example.data.AppDatabase
import com.example.data.RoutingRuleRepository
import com.example.data.VlessPreferencesRepository
import com.example.log.VpnLogger
import com.example.network.MtuDetector
import com.example.telemetry.AppTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

/**
 * Handles both device reboot auto-connect ([Intent.ACTION_BOOT_COMPLETED]) and
 * seamless in-place APK upgrades ([Intent.ACTION_MY_PACKAGE_REPLACED]).
 *
 * On package replacement:
 * - Preserves all Room profiles, subscriptions, selected apps, DataStore settings, and Keystore keys.
 * - Cleans up stale runtime config caches and legacy non-app routing rules.
 * - Records the upgrade transition in diagnostics and AppMetrica (`app_upgraded`).
 * - Automatically restores the VPN tunnel if it was active right before the upgrade (or if
 *   boot auto-connect is enabled) and system VPN consent is already granted.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isPackageReplaced = action == Intent.ACTION_MY_PACKAGE_REPLACED
        val isBootCompleted = action == Intent.ACTION_BOOT_COMPLETED
        if (!isPackageReplaced && !isBootCompleted) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        VpnLogger.init(appContext)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val prefsRepo = VlessPreferencesRepository(appContext)
                val settings = prefsRepo.settingsFlow.first()
                val db = AppDatabase.getDatabase(appContext)

                if (isPackageReplaced) {
                    val cleanedRules = runCatching {
                        RoutingRuleRepository(db.routingRuleDao()).cleanupLegacyNonAppRules()
                    }.getOrDefault(0)
                    clearStaleRuntimeConfigCaches(appContext)

                    val fromCode = settings.lastKnownVersionCode
                    val toCode = BuildConfig.VERSION_CODE
                    prefsRepo.setLastKnownVersionCode(toCode)

                    val profilesCount = runCatching { db.profileDao().getAllProfiles().size }.getOrDefault(0)
                    VpnLogger.logAction(
                        "Обновление",
                        "Бесшовное обновление: build $fromCode -> $toCode (v${BuildConfig.VERSION_NAME}), профилей: $profilesCount, очищено устаревших правил: $cleanedRules"
                    )
                    AppTelemetry.trackEvent(
                        "app_upgraded",
                        mapOf(
                            "trigger" to "my_package_replaced",
                            "from_version_code" to fromCode,
                            "to_version_code" to toCode,
                            "to_version_name" to BuildConfig.VERSION_NAME,
                            "profiles_preserved" to profilesCount,
                            "was_vpn_active" to settings.wasVpnActive,
                            "legacy_rules_cleaned" to cleanedRules
                        )
                    )
                }

                val shouldStartVpn = if (isPackageReplaced) {
                    settings.wasVpnActive || settings.autoConnectOnBoot
                } else {
                    settings.autoConnectOnBoot
                }
                if (!shouldStartVpn) return@launch

                if (VpnService.prepare(appContext) != null) {
                    VpnLogger.logAction(
                        if (isPackageReplaced) "Обновление" else "Автозапуск",
                        "Пропущено восстановление VPN: требуется системное разрешение VPN."
                    )
                    return@launch
                }

                val selected = db.profileDao().getSelectedProfile()
                if (selected == null) {
                    VpnLogger.logAction(
                        if (isPackageReplaced) "Обновление" else "Автозапуск",
                        "Пропущено восстановление VPN: нет выбранного профиля."
                    )
                    return@launch
                }

                val startIntent = Intent(appContext, VlessVpnService::class.java).apply {
                    this.action = VlessVpnService.ACTION_START
                    putExtra(VlessVpnService.EXTRA_PROFILE_ID, selected.id)
                    putExtra(VlessVpnService.EXTRA_ROUTING_MODE, settings.routingMode)
                    putExtra(VlessVpnService.EXTRA_DNS_LEAK, true)
                    putExtra(VlessVpnService.EXTRA_BLOCK_IPV6, true)
                    putExtra(VlessVpnService.EXTRA_MTU, MtuDetector.AUTO_MTU)
                }

                val eventTag = if (isPackageReplaced) "Обновление" else "Автозапуск"
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appContext.startForegroundService(startIntent)
                    } else {
                        appContext.startService(startIntent)
                    }
                    VpnLogger.logAction(
                        eventTag,
                        if (isPackageReplaced) {
                            "VPN автоматически восстановлен после обновления: ${selected.name}"
                        } else {
                            "VPN запущен после перезагрузки: ${selected.name}"
                        }
                    )
                } catch (e: Exception) {
                    VpnLogger.logAction(
                        eventTag,
                        "ОС ограничила фоновый FGS (${e.javaClass.simpleName}) — показано уведомление для быстрого запуска."
                    )
                    VpnNotificationHelper.postReconnectPromptNotification(appContext, selected.name)
                }
            } catch (e: Exception) {
                VpnLogger.logError("Автозапуск", "Ошибка обработки системного события $action", e)
                AppTelemetry.trackError("boot_receiver_failed", "Failed handling $action", e)
            } finally {
                AppTelemetry.flushLogBuffer(trigger = if (isPackageReplaced) "package_replaced" else "boot_completed")
                pendingResult.finish()
            }
        }
    }

    private fun clearStaleRuntimeConfigCaches(context: Context) {
        val tempFiles = listOf("singbox_config.json", "xray_config.json", "hev_tunnel.yml")
        tempFiles.forEach { name ->
            runCatching {
                val f = File(context.filesDir, name)
                if (f.exists()) f.delete()
            }
        }
    }
}
