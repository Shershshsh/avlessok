package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.RoutingRule
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.VlessVpnService

@Composable
fun DashboardScreen(
    viewModel: VpnViewModel,
    onNavigateToProfiles: () -> Unit,
    onNavigateToRules: (() -> Unit)? = null,
    onToggleConnection: (() -> Unit)? = null,
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val vpnState by viewModel.vpnState.collectAsStateWithLifecycle()
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val selectedProfile by viewModel.selectedProfile.collectAsStateWithLifecycle()
    val allProfiles by viewModel.allProfiles.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val routingMode by viewModel.routingMode.collectAsStateWithLifecycle()
    val dnsLeakEnabled by viewModel.dnsLeakEnabled.collectAsStateWithLifecycle()
    val blockIpv6Enabled by viewModel.blockIpv6Enabled.collectAsStateWithLifecycle()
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

    // Diagnostics collectors
    val lastGeneratedConfig by viewModel.lastGeneratedConfig.collectAsStateWithLifecycle()
    val singBoxPid by viewModel.singBoxPid.collectAsStateWithLifecycle()
    val singBoxLastOutput by viewModel.singBoxLastOutput.collectAsStateWithLifecycle()
    val tunFd by viewModel.tunFd.collectAsStateWithLifecycle()
    val singBoxOutputLog by viewModel.singBoxOutputLog.collectAsStateWithLifecycle()
    val singBoxVersion by viewModel.singBoxVersion.collectAsStateWithLifecycle()
    val activeMtuSummary by viewModel.activeMtuSummary.collectAsStateWithLifecycle()
    val tunnelHealthWarning by viewModel.tunnelHealthWarning.collectAsStateWithLifecycle()

    var isDropdownExpanded by remember { mutableStateOf(false) }
    var isDebugExpanded by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Top Status Header
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = "Статус защиты",
                        tint = if (vpnState == VlessVpnService.ConnectionStatus.CONNECTED) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = when (vpnState) {
                                VlessVpnService.ConnectionStatus.CONNECTED -> "Туннель активен"
                                VlessVpnService.ConnectionStatus.CONNECTING -> "Установка соединения..."
                                VlessVpnService.ConnectionStatus.DISCONNECTING -> "Отключение..."
                                else -> "vlessok • Готов к работе"
                            },
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = buildString {
                                append(if (dnsLeakEnabled) "DNS-защита" else "DNS локальный")
                                append(" • ")
                                append(if (blockIpv6Enabled) "IPv6-блок" else "IPv6 разрешён")
                            },
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                val statusBg = when (vpnState) {
                    VlessVpnService.ConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
                    VlessVpnService.ConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.12f)
                }
                val statusFg = when (vpnState) {
                    VlessVpnService.ConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.secondary
                    VlessVpnService.ConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(statusBg)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = when (vpnState) {
                            VlessVpnService.ConnectionStatus.CONNECTED -> "ОНЛАЙН"
                            VlessVpnService.ConnectionStatus.CONNECTING -> "ЗАПУСК"
                            VlessVpnService.ConnectionStatus.DISCONNECTING -> "СТОП"
                            else -> "ОФФЛАЙН"
                        },
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = statusFg
                    )
                }
            }
        }

        // 1b. Real-time Tunnel Handshake / Health Warning Banner (shown when core rejects or stalls while connected)
        val activeWarning = tunnelHealthWarning
        AnimatedVisibility(visible = vpnState == VlessVpnService.ConnectionStatus.CONNECTED && activeWarning != null) {
            if (activeWarning != null) {
                TunnelHealthWarningCard(
                    warning = activeWarning,
                    onReconnect = { viewModel.reconnectVpn() },
                    onOpenDiagnostics = { isDebugExpanded = true }
                )
            }
        }

        // 2. Live Telemetry Card (shown when connected)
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

        // 3. Real-time Logs & Expandable Core Diagnostics
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF15191D))
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    if (vpnState == VlessVpnService.ConnectionStatus.CONNECTED) Color(0xFF2ECD71)
                                    else Color(0xFFE74C3C),
                                    CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "ЖУРНАЛ СОБЫТИЙ",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF8B949E),
                            fontFamily = MonoFontFamily
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { isDebugExpanded = !isDebugExpanded },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .testTag("diagnostics_toggle")
                        ) {
                            Text(
                                text = if (isDebugExpanded) "СКРЫТЬ JSON" else "ДИАГНОСТИКА",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF58A6FF)
                            )
                        }
                        IconButton(
                            onClick = { viewModel.clearLogs() },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("clear_logs_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Очистить журнал",
                                tint = Color(0xFF8B949E),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = isDebugExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0D1117))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            "Версия ядра: $singBoxVersion",
                            fontSize = 10.sp,
                            color = Color(0xFFC9D1D9),
                            fontFamily = MonoFontFamily
                        )
                        Text(
                            "PID: ${if (singBoxPid > 0) "$singBoxPid" else "Нет"} • TUN FD: ${if (tunFd > 0) "$tunFd" else "Закрыт"} • MTU: $activeMtuSummary",
                            fontSize = 10.sp,
                            color = Color(0xFFC9D1D9),
                            fontFamily = MonoFontFamily
                        )
                        Text(
                            "Последний вывод: ${singBoxLastOutput.ifEmpty { "Нет" }}",
                            fontSize = 10.sp,
                            color = Color(0xFF8B949E),
                            fontFamily = MonoFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val logLines = singBoxOutputLog.joinToString("\n")
                                    val debugText = """
                                        === ДИАГНОСТИКА VLESSOK ===
                                        Версия ядра: $singBoxVersion
                                        Режим: $routingMode (правил: ${routingRules.size})
                                        PID: ${if (singBoxPid > 0) "$singBoxPid" else "Не запущен"}
                                        TUN fd: ${if (tunFd > 0) "$tunFd" else "Закрыт"}
                                        MTU: $activeMtuSummary
                                        Задержка: ${latencyMs?.let { "$it мс" } ?: "н/д"}
                                        
                                        === КОНФИГУРАЦИЯ ===
                                        ${lastGeneratedConfig.ifEmpty { "Нет конфигурации" }}
                                        
                                        === ПОСЛЕДНИЕ СТРОКИ ЯДРА И TUN2SOCKS ===
                                        ${logLines.ifEmpty { "Нет записей" }}
                                    """.trimIndent()
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("vlessok_debug", debugText))
                                    onShowMessage("Отладочная информация скопирована")
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 40.dp)
                                    .testTag("copy_debug_button"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Копировать отчёт",
                                    modifier = Modifier.size(13.dp),
                                    tint = Color(0xFF58A6FF)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Копировать диагностику и JSON", fontSize = 11.sp, color = Color(0xFF58A6FF))
                            }
                        }
                    }
                }

                HorizontalDivider(color = Color(0xFF30363D), thickness = 1.dp)
                Spacer(modifier = Modifier.height(6.dp))

                val lazyListState = rememberLazyListState()
                LaunchedEffect(logs.size) {
                    if (logs.isNotEmpty()) {
                        lazyListState.animateScrollToItem(logs.size - 1)
                    }
                }

                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (logs.isEmpty()) {
                        item {
                            Text(
                                text = "Туннель отключён. Нажмите «ПОДКЛЮЧИТЬ» ниже или добавьте профиль VLESS / Hysteria 2.",
                                color = Color(0xFF8B949E),
                                fontSize = 11.sp,
                                fontFamily = MonoFontFamily
                            )
                        }
                    } else {
                        items(logs) { logLine ->
                            val isError = logLine.contains("ОШИБКА", ignoreCase = true) ||
                                logLine.contains("ERROR", ignoreCase = true) ||
                                logLine.contains("Сбой", ignoreCase = true)
                            Text(
                                text = logLine,
                                color = if (isError) Color(0xFFF85149) else Color(0xFFC9D1D9),
                                fontSize = 11.sp,
                                fontFamily = MonoFontFamily,
                                modifier = Modifier.padding(vertical = 1.dp)
                            )
                        }
                    }
                }
            }
        }

        // Actionable hint when RULE mode has no PROXY rules
        val hasProxyRules = routingRules.any { it.action == RoutingRule.ACTION_PROXY }
        if (routingMode == "RULE" && !hasProxyRules) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("empty_rule_mode_hint"),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.38f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "В режиме RULE не выбраны правила VPN — весь трафик идёт напрямую.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 6.dp)
                    )
                    if (onNavigateToRules != null) {
                        TextButton(
                            onClick = onNavigateToRules,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.heightIn(min = 36.dp)
                        ) {
                            Text("Правила", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        TextButton(
                            onClick = { viewModel.setRoutingMode("GLOBAL") },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.heightIn(min = 36.dp)
                        ) {
                            Text("GLOBAL", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 4. Lower Thumb Zone: Ping + Protocol Chips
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
                label = "Задержка (нажмите)",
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

        // 5. Lower Thumb Zone: Server Selector Dropdown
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
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Активный профиль",
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Выбранный сервер",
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

        // 6. Bottom Thumb Control Dock: RULE / GLOBAL Switcher + Connect Button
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
