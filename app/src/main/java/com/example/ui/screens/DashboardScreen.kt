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
    onCopyDiagnostics: (() -> Unit)? = null,
    onShareDiagnostics: (() -> Unit)? = null,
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
    val singBoxPid by viewModel.singBoxPid.collectAsStateWithLifecycle()
    val singBoxLastOutput by viewModel.singBoxLastOutput.collectAsStateWithLifecycle()
    val tunFd by viewModel.tunFd.collectAsStateWithLifecycle()
    val singBoxVersion by viewModel.singBoxVersion.collectAsStateWithLifecycle()
    val activeMtuSummary by viewModel.activeMtuSummary.collectAsStateWithLifecycle()
    val tunnelHealthWarning by viewModel.tunnelHealthWarning.collectAsStateWithLifecycle()

    var isDropdownExpanded by remember { mutableStateOf(false) }
    var isDebugExpanded by rememberSaveable { mutableStateOf(false) }

    val proxyRulesCount = remember(routingRules) {
        routingRules.count { it.action == RoutingRule.ACTION_PROXY }
    }

    val performCopyDiagnostics: () -> Unit = {
        if (onCopyDiagnostics != null) {
            onCopyDiagnostics()
        } else {
            val text = viewModel.buildRedactedDiagnosticsText()
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("vlessok_diagnostics", text))
            onShowMessage("Диагностика скопирована (ключи скрыты)")
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Tunnel Health Warning Banner (shown only if active tunnel stalls or rejects)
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

        // 2. Clean Hero Status Stage (shrinks gracefully when Diagnostics is expanded)
        if (!isDebugExpanded) {
            HeroConnectionStage(
                vpnState = vpnState,
                profileName = (activeProfile ?: selectedProfile)?.name,
                hasAnyProfiles = allProfiles.isNotEmpty(),
                routingMode = routingMode,
                proxyRulesCount = proxyRulesCount,
                dnsLeakEnabled = dnsLeakEnabled,
                blockIpv6Enabled = blockIpv6Enabled,
                onAddFirstProfile = onNavigateToProfiles,
                modifier = Modifier.weight(1f)
            )
        }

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

        // 4. Collapsible Journal & Diagnostics Card (zero hardcoded hex colors, 48.dp touch targets)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isDebugExpanded) Modifier.weight(1f) else Modifier),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { isDebugExpanded = !isDebugExpanded }
                        .testTag("diagnostics_toggle"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        val indicatorColor = when (vpnState) {
                            VlessVpnService.ConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.secondary
                            VlessVpnService.ConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.outline
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(indicatorColor, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isDebugExpanded) "Журнал и диагностика" else "Журнал событий",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            val previewLine = logs.lastOrNull() ?: "Событий пока нет"
                            Text(
                                text = previewLine,
                                fontSize = 10.sp,
                                fontFamily = MonoFontFamily,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (isDebugExpanded) "Свернуть" else "Диагностика",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = if (isDebugExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (isDebugExpanded) "Свернуть диагностику" else "Открыть диагностику",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                AnimatedVisibility(visible = isDebugExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Core telemetry summary
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.12f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = "Ядро: ${singBoxVersion.ifBlank { "не определено" }}",
                                    fontSize = 11.sp,
                                    fontFamily = MonoFontFamily,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "PID: ${if (singBoxPid > 0) "$singBoxPid" else "—"} • TUN: ${if (tunFd > 0) "FD $tunFd" else "закрыт"} • MTU: $activeMtuSummary",
                                    fontSize = 11.sp,
                                    fontFamily = MonoFontFamily,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (singBoxLastOutput.isNotBlank()) {
                                    Text(
                                        text = "Вывод: $singBoxLastOutput",
                                        fontSize = 10.sp,
                                        fontFamily = MonoFontFamily,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Action row: Share .txt report, Copy redacted text, Clear log
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (onShareDiagnostics != null) {
                                Button(
                                    onClick = onShareDiagnostics,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("share_debug_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = "Поделиться отчётом",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Отчёт (.txt)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }

                            OutlinedButton(
                                onClick = performCopyDiagnostics,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("copy_debug_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Копировать диагностику",
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Копировать", fontSize = 12.sp)
                            }

                            IconButton(
                                onClick = { viewModel.clearLogs() },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("clear_logs_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Очистить журнал",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Scrollable real-time log feed
                        val lazyListState = rememberLazyListState()
                        LaunchedEffect(logs.size) {
                            if (logs.isNotEmpty()) {
                                lazyListState.animateScrollToItem(logs.size - 1)
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.12f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = true)
                        ) {
                            LazyColumn(
                                state = lazyListState,
                                contentPadding = PaddingValues(10.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                if (logs.isEmpty()) {
                                    item {
                                        Text(
                                            text = "Журнал пуст. Все ваши действия и события VPN будут записываться сюда.",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                            color = if (isError) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            fontSize = 11.sp,
                                            fontFamily = MonoFontFamily,
                                            modifier = Modifier.padding(vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Actionable hint when RULE mode has no PROXY rules
        if (routingMode == "RULE" && proxyRulesCount == 0) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("empty_rule_mode_hint"),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "В режиме RULE не выбраны правила — трафик идёт напрямую.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 6.dp)
                    )
                    if (onNavigateToRules != null) {
                        TextButton(
                            onClick = onNavigateToRules,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Правила", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        TextButton(
                            onClick = { viewModel.setRoutingMode("GLOBAL") },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("GLOBAL", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 6. Lower Thumb Zone: Ping + Protocol Chips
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

        // 7. Lower Thumb Zone: Server Selector Dropdown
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
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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

        // 8. Bottom Thumb Control Dock: RULE / GLOBAL Switcher + Connect Button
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
