package com.example.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import com.example.data.AppDatabase
import com.example.data.VlessPreferencesRepository
import com.example.log.VpnLogger
import com.example.network.MtuDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Restores the last selected VPN connection after device reboot when the user
 * explicitly enabled auto-connect in Settings and has already granted VPN consent.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        VpnLogger.init(appContext)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val settings = VlessPreferencesRepository(appContext).settingsFlow.first()
                if (!settings.autoConnectOnBoot) return@launch

                if (VpnService.prepare(appContext) != null) {
                    VpnLogger.logAction("Автозапуск", "Пропущен: требуется подтверждение разрешения VPN.")
                    return@launch
                }

                val selected = AppDatabase.getDatabase(appContext).profileDao().getSelectedProfile()
                if (selected == null) {
                    VpnLogger.logAction("Автозапуск", "Пропущен: нет выбранного профиля.")
                    return@launch
                }

                val startIntent = Intent(appContext, VlessVpnService::class.java).apply {
                    this.action = VlessVpnService.ACTION_START
                    putExtra(VlessVpnService.EXTRA_PROFILE_ID, selected.id)
                    putExtra(VlessVpnService.EXTRA_ROUTING_MODE, settings.routingMode)
                    putExtra(VlessVpnService.EXTRA_DNS_LEAK, settings.dnsLeakProtection)
                    putExtra(VlessVpnService.EXTRA_BLOCK_IPV6, settings.blockIpv6)
                    putExtra(VlessVpnService.EXTRA_MTU, MtuDetector.AUTO_MTU)
                }

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appContext.startForegroundService(startIntent)
                    } else {
                        appContext.startService(startIntent)
                    }
                    VpnLogger.logAction("Автозапуск", "VPN запущен после перезагрузки: ${selected.name}")
                } catch (e: Exception) {
                    VpnLogger.logAction("Автозапуск", "ОС ограничила фоновый FGS (${e.javaClass.simpleName}) — показано уведомление.")
                    VpnNotificationHelper.postReconnectPromptNotification(appContext, selected.name)
                }
            } catch (e: Exception) {
                VpnLogger.logError("Автозапуск", "Ошибка автозапуска VPN", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
