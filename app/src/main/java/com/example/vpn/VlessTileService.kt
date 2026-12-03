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
    }

    private var listenerScope: CoroutineScope? = null
    private var stateJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listenerScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        listenerScope = scope

        stateJob = scope.launch {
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
        listenerScope?.cancel()
        listenerScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val status = VlessVpnService.vpnState.value
        if (status == VlessVpnService.ConnectionStatus.CONNECTED ||
            status == VlessVpnService.ConnectionStatus.CONNECTING
        ) {
            val stopIntent = Intent(this, VlessVpnService::class.java).apply {
                action = VlessVpnService.ACTION_STOP
            }
            startService(stopIntent)
            return
        }

        if (status == VlessVpnService.ConnectionStatus.DISCONNECTED) {
            if (VpnService.prepare(this) != null) {
                openAppScreen()
                return
            }

            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val db = AppDatabase.getDatabase(applicationContext)
                val selected = db.profileDao().getSelectedProfile()
                if (selected == null) {
                    openAppScreen()
                    return@launch
                }
                val settings = VlessPreferencesRepository(applicationContext).settingsFlow.first()
                val intent = Intent(applicationContext, VlessVpnService::class.java).apply {
                    action = VlessVpnService.ACTION_START
                    putExtra(VlessVpnService.EXTRA_PROFILE_ID, selected.id)
                    putExtra(VlessVpnService.EXTRA_ROUTING_MODE, settings.routingMode)
                    putExtra(VlessVpnService.EXTRA_DNS_LEAK, settings.dnsLeakProtection)
                    putExtra(VlessVpnService.EXTRA_BLOCK_IPV6, settings.blockIpv6)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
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
