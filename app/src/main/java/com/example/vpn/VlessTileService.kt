package com.example.vpn

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.MainActivity
import com.example.R
import com.example.data.AppDatabase
import com.example.data.VlessPreferencesRepository
import com.example.log.VpnLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class VlessTileService : TileService() {

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, VlessTileService::class.java))
            } catch (_: Exception) {
            }
        }

        /**
         * Requests Android 13+ (API 33+) to show the native system dialog pinning
         * the vlessok Quick Settings tile directly into the notification shade.
         * Returns false on older Android versions where manual addition is required.
         */
        fun requestPinTile(context: Context, onResult: (String) -> Unit): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                return false
            }
            return try {
                val sbm = context.getSystemService(android.app.StatusBarManager::class.java)
                    ?: return false
                val component = ComponentName(context, VlessTileService::class.java)
                val icon = android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_tile_vpn)
                sbm.requestAddTileService(
                    component,
                    context.getString(R.string.qs_tile_label),
                    icon,
                    context.mainExecutor
                ) { resultCode ->
                    val message = when (resultCode) {
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                            "Плитка «vlessok VPN» добавлена в шторку!"
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                            "Плитка «vlessok VPN» уже находится в шторке."
                        else ->
                            "Добавление плитки отменено."
                    }
                    onResult(message)
                }
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var clickJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        stateJob?.cancel()
        stateJob = tileScope.launch {
            combine(
                VlessVpnService.vpnState,
                VlessVpnService.activeProfile
            ) { status, profile -> status to profile }
                .collect { (status, profile) ->
                    updateTileUi(status, profile?.name)
                }
        }
    }

    override fun onStopListening() {
        stateJob?.cancel()
        stateJob = null
        super.onStopListening()
    }

    override fun onDestroy() {
        clickJob?.cancel()
        stateJob?.cancel()
        tileScope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        VpnLogger.init(applicationContext)
        val status = VlessVpnService.vpnState.value
        if (status == VlessVpnService.ConnectionStatus.CONNECTED ||
            status == VlessVpnService.ConnectionStatus.CONNECTING
        ) {
            VpnLogger.logAction("Плитка", "Нажата плитка быстрых настроек: остановка VPN")
            val stopIntent = Intent(this, VlessVpnService::class.java).apply {
                action = VlessVpnService.ACTION_STOP
            }
            try {
                startService(stopIntent)
            } catch (e: Exception) {
                VpnLogger.log("Не удалось остановить VPN с плитки: ${e.message}")
            }
            return
        }

        if (status == VlessVpnService.ConnectionStatus.DISCONNECTED) {
            if (VpnService.prepare(this) != null) {
                VpnLogger.logAction("Плитка", "Нет разрешения VPN — открытие приложения")
                openAppScreen()
                return
            }

            clickJob?.cancel()
            clickJob = tileScope.launch(Dispatchers.IO) {
                val db = AppDatabase.getDatabase(applicationContext)
                val selected = db.profileDao().getSelectedProfile()
                if (selected == null) {
                    VpnLogger.logAction("Плитка", "Профиль не выбран — открытие приложения")
                    openAppScreen()
                    return@launch
                }
                val settings = VlessPreferencesRepository(applicationContext).settingsFlow.first()
                VpnLogger.logAction("Плитка", "Запуск VPN с плитки: профиль «${selected.name}», режим ${settings.routingMode}")
                val intent = Intent(applicationContext, VlessVpnService::class.java).apply {
                    action = VlessVpnService.ACTION_START
                    putExtra(VlessVpnService.EXTRA_PROFILE_ID, selected.id)
                    putExtra(VlessVpnService.EXTRA_ROUTING_MODE, settings.routingMode)
                    putExtra(VlessVpnService.EXTRA_DNS_LEAK, settings.dnsLeakProtection)
                    putExtra(VlessVpnService.EXTRA_BLOCK_IPV6, settings.blockIpv6)
                    putExtra(VlessVpnService.EXTRA_MTU, com.example.network.MtuDetector.AUTO_MTU)
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(intent)
                    } else {
                        startService(intent)
                    }
                } catch (e: Exception) {
                    VpnLogger.log("Не удалось запустить VPN с плитки: ${e.message}")
                }
            }
        }
    }

    private fun updateTileUi(status: VlessVpnService.ConnectionStatus, profileName: String?) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.qs_tile_label)
        when (status) {
            VlessVpnService.ConnectionStatus.CONNECTED -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = profileName ?: "Подключено"
                }
            }
            VlessVpnService.ConnectionStatus.CONNECTING -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Подключение..."
                }
            }
            VlessVpnService.ConnectionStatus.DISCONNECTING -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Отключение..."
                }
            }
            VlessVpnService.ConnectionStatus.DISCONNECTED -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Отключён"
                }
            }
        }
        tile.updateTile()
    }

    private fun openAppScreen() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                42,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
