package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.RoutingRule
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.VlessVpnService

@Composable
fun DashboardScreen(
    viewModel: VpnViewModel,
    onNavigateToProfiles: () -> Unit,
    onNavigateToRules: (() -> Unit)? = null,
    onNavigateToDiagnostics: (() -> Unit)? = null,
    onToggleConnection: (() -> Unit)? = null,
    onOpenUpdateUrl: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val vpnState by viewModel.vpnState.collectAsStateWithLifecycle()
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val selectedProfile by viewModel.selectedProfile.collectAsStateWithLifecycle()
    val allProfiles by viewModel.allProfiles.collectAsStateWithLifecycle()
    val routingMode by viewModel.routingMode.collectAsStateWithLifecycle()
    val latencyMs by viewModel.latencyMs.collectAsStateWithLifecycle()
    val isPinging by viewModel.isPinging.collectAsStateWithLifecycle()
    val routingRules by viewModel.routingRules.collectAsStateWithLifecycle()

    // Live Traffic & Exit IP collectors
    val rxSpeed by viewModel.rxSpeedBytesPerSec.collectAsStateWithLifecycle()
    val txSpeed by viewModel.txSpeedBytesPerSec.collectAsStateWithLifecycle()
    val sessionRx by viewModel.sessionRxBytes.collectAsStateWithLifecycle()
    val sessionTx by viewModel.sessionTxBytes.collectAsStateWithLifecycle()
    val connectedSinceMs by viewModel.connectedSinceMs.collectAsStateWithLifecycle()
    val exitIpInfo by viewModel.exitIpInfo.collectAsStateWithLifecycle()
    val isCheckingIp by viewModel.isCheckingIp.collectAsStateWithLifecycle()
    val tunnelHealthWarning by viewModel.tunnelHealthWarning.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val dismissedUpdateTag by viewModel.dismissedUpdateTag.collectAsStateWithLifecycle()

    var isDropdownExpanded by remember { mutableStateOf(false) }

    val proxyRulesCount = remember(routingRules) {
        routingRules.count {
            it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Tunnel Health Warning Banner (shown only if active tunnel stalls or rejects)
        val activeWarning = tunnelHealthWarning
        AnimatedVisibility(visible = vpnState == VlessVpnService.ConnectionStatus.CONNECTED && activeWarning != null) {
            if (activeWarning != null) {
                TunnelHealthWarningCard(
                    warning = activeWarning,
                    onReconnect = { viewModel.reconnectVpn() },
                    onOpenDiagnostics = { onNavigateToDiagnostics?.invoke() }
                )
            }
        }

        // 1b. Dismissible GitHub Release Update Banner
        val availableUpdate = (updateState as? VpnViewModel.UpdateUiState.Available)?.release
        AnimatedVisibility(
            visible = availableUpdate != null && dismissedUpdateTag != availableUpdate.tagName
        ) {
            if (availableUpdate != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dashboard_update_banner"),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SystemUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Обновление ${availableUpdate.tagName}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Ставится поверх, все данные сохранятся",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = {
                                viewModel.recordUpdateDownloadOpened(availableUpdate)
                                if (onOpenUpdateUrl != null) {
                                    onOpenUpdateUrl(availableUpdate.downloadUrl)
                                } else {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(availableUpdate.downloadUrl))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("dashboard_download_update_button")
                        ) {
                            Text("Скачать", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        IconButton(
                            onClick = { viewModel.dismissUpdateBanner(availableUpdate.tagName) },
                            modifier = Modifier.testTag("dismiss_update_banner_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Скрыть баннер обновления",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // 2. Clean Hero Status Stage — uncluttered focal point
        HeroConnectionStage(
            vpnState = vpnState,
            profileName = (activeProfile ?: selectedProfile)?.name,
            hasAnyProfiles = allProfiles.isNotEmpty(),
            routingMode = routingMode,
            proxyRulesCount = proxyRulesCount,
            onAddFirstProfile = onNavigateToProfiles,
            modifier = Modifier.weight(1f)
        )

        // 3. Live Telemetry Card (shown when connected)
        AnimatedVisibility(visible = vpnState == VlessVpnService.ConnectionStatus.CONNECTED) {
            LiveTelemetryCard(
                rxSpeedBytesPerSec = rxSpeed,
                txSpeedBytesPerSec = txSpeed,
                sessionRxBytes = sessionRx,
                sessionTxBytes = sessionTx,
                connectedSinceMs = connectedSinceMs,
                exitIpInfo = exitIpInfo,
                isCheckingIp = isCheckingIp,
                onCheckIp = { viewModel.checkExitIp(userInitiated = true) }
            )
        }

        // 4. Actionable hint when RULE mode has no PROXY rules
        if (routingMode == "RULE" && proxyRulesCount == 0) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("empty_rule_mode_hint"),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Не выбраны приложения — трафик идёт напрямую.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 6.dp)
                    )
                    if (onNavigateToRules != null) {
                        TextButton(
                            onClick = onNavigateToRules,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Выбрать", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        TextButton(
                            onClick = { viewModel.setRoutingMode("GLOBAL") },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Весь трафик", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 5. Lower Thumb Zone: Ping + Protocol Chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val latencyText = when {
                isPinging -> "Замер..."
                latencyMs != null -> "$latencyMs мс"
                selectedProfile == null -> "--"
                else -> "Нет ответа"
            }
            InfoChip(
                label = "Задержка",
                value = latencyText,
                icon = Icons.Default.Speed,
                onClick = { viewModel.measureLatency() },
                modifier = Modifier
                    .weight(1f)
                    .testTag("latency_chip")
            )
            val currentProf = activeProfile ?: selectedProfile
            val transportStr = when {
                currentProf == null -> "VLESS / HY2"
                currentProf.isHysteria2 -> "HY2 / QUIC"
                else -> "${currentProf.type.uppercase()} / ${currentProf.security.uppercase()}"
            }
            InfoChip(
                label = "Протокол",
                value = transportStr,
                icon = Icons.Default.Security,
                modifier = Modifier.weight(1f)
            )
        }

        // 6. Lower Thumb Zone: Server Selector Dropdown
        Box(modifier = Modifier.fillMaxWidth()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (allProfiles.isEmpty()) {
                            onNavigateToProfiles()
                        } else {
                            isDropdownExpanded = true
                        }
                    }
                    .testTag("profile_selector_card"),
                shape = RoundedCornerShape(20.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Активный профиль",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Сервер",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = selectedProfile?.name ?: "Профиль не выбран (нажмите для импорта)",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.ArrowDropDown,
                        contentDescription = "Открыть список серверов"
                    )
                }
            }

            DropdownMenu(
                expanded = isDropdownExpanded,
                onDismissRequest = { isDropdownExpanded = false },
                modifier = Modifier.fillMaxWidth(0.9f)
            ) {
                allProfiles.forEach { profile ->
                    val isCurrent = profile.id == selectedProfile?.id
                    DropdownMenuItem(
                        text = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = profile.name,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${profile.server}:${profile.port} • ${profile.protocolBadge} • ${profile.coreEngineLabel}",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isCurrent) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = "Выбран",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        },
                        onClick = {
                            isDropdownExpanded = false
                            viewModel.selectProfile(profile.id)
                        }
                    )
                }
            }
        }

        // 7. Bottom Thumb Control Dock: RULE / GLOBAL Switcher + Connect Button
        BottomControlDock(
            vpnState = vpnState,
            routingMode = routingMode,
            onSetMode = { viewModel.setRoutingMode(it) },
            onToggleConnection = {
                onToggleConnection?.invoke() ?: viewModel.toggleVpnConnection(context)
            }
        )
    }
}
