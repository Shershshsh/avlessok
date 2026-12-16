package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R

/**
 * Centralizes foreground VPN notifications and boot auto-connect fallback prompts.
 */
object VpnNotificationHelper {
    const val SERVICE_NOTIFICATION_ID = 48291
    const val SERVICE_CHANNEL_ID = "vless_vpn_service_channel"
    private const val BOOT_CHANNEL_ID = "vless_vpn_boot_channel"
    private const val BOOT_NOTIFICATION_ID = 48302

    fun ensureServiceChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                SERVICE_CHANNEL_ID,
                context.getString(R.string.vpn_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = context.getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    fun buildServiceNotification(context: Context, contentText: String): Notification {
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(context, VlessVpnService::class.java).apply {
            action = VlessVpnService.ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            context,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(context, SERVICE_CHANNEL_ID)
            .setContentTitle(context.getString(R.string.vpn_notification_title))
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_tile_vpn)
            .setContentIntent(contentPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.vpn_action_disconnect),
                stopPendingIntent
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    fun updateServiceNotification(context: Context, contentText: String) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(SERVICE_NOTIFICATION_ID, buildServiceNotification(context, contentText))
        } catch (_: Exception) {
        }
    }

    fun postReconnectPromptNotification(context: Context, profileName: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    BOOT_CHANNEL_ID,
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
                BOOT_NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(context, BOOT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tile_vpn)
                .setContentTitle("vlessok готов к подключению")
                .setContentText("Нажмите, чтобы подключить профиль «$profileName»")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(BOOT_NOTIFICATION_ID, notification)
        } catch (_: Exception) {
        }
    }
}
