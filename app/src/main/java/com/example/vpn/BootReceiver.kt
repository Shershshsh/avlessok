package com.example.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.AppDatabase
import com.example.data.VlessPreferencesRepository
import com.example.log.VpnLogger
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
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val settings = VlessPreferencesRepository(appContext).settingsFlow.first()
                if (!settings.autoConnectOnBoot) return@launch

                if (VpnService.prepare(appContext) != null) {
                    VpnLogger.log("Автозапуск пропущен: требуется подтверждение разрешения VPN.")
                    return@launch
                }

                val selected = AppDatabase.getDatabase(appContext).profileDao().getSelectedProfile()
                if (selected == null) {
                    VpnLogger.log("Автозапуск пропущен: нет выбранного профиля.")
                    return@launch
                }

                val startIntent = Intent(appContext, VlessVpnService::class.java).apply {
                    this.action = VlessVpnService.ACTION_START
                    putExtra(VlessVpnService.EXTRA_PROFILE_ID, selected.id)
                    putExtra(VlessVpnService.EXTRA_ROUTING_MODE, settings.routingMode)
                    putExtra(VlessVpnService.EXTRA_DNS_LEAK, settings.dnsLeakProtection)
                    putExtra(VlessVpnService.EXTRA_BLOCK_IPV6, settings.blockIpv6)
                    putExtra(VlessVpnService.EXTRA_MTU, settings.mtu)
                }

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appContext.startForegroundService(startIntent)
                    } else {
                        appContext.startService(startIntent)
                    }
                    VpnLogger.log("Автозапуск VPN после перезагрузки: ${selected.name}")
                } catch (e: Exception) {
                    // Android 14/15 may restrict background FGS start on BOOT_COMPLETED:
                    // post a one-tap notification instead of crashing.
                    VpnLogger.log("ОС ограничила фоновый автозапуск VPN (${e.javaClass.simpleName}) — показано уведомление.")
                    postReconnectPromptNotification(appContext, selected.name)
                }
            } catch (e: Exception) {
                VpnLogger.log("Ошибка автозапуска VPN: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun postReconnectPromptNotification(context: Context, profileName: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channelId = "vless_vpn_boot_channel"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    channelId,
                    "Автозапуск VPN",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                nm.createNotificationChannel(channel)
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                48302,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_tile_vpn)
                .setContentTitle("vlessok готов к подключению")
                .setContentText("Нажмите, чтобы подключить профиль «$profileName»")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(48302, notification)
        } catch (_: Exception) {
        }
    }
}
