package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.network.LatencyChecker
import com.example.network.TrafficFormatter
import com.example.ui.theme.MonoFontFamily
import com.example.vpn.TunnelHealthWarning
import com.example.vpn.VlessVpnService
import kotlinx.coroutines.delay

@Composable
fun TunnelHealthWarningCard(
    warning: TunnelHealthWarning,
    onReconnect: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("tunnel_health_warning_card"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = "Предупреждение туннеля",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp).padding(top = 1.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = warning.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = warning.message,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onReconnect,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("warning_reconnect_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Переподключить VPN",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Переподключить", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onOpenDiagnostics,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.35f)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("warning_diagnostics_button")
                ) {
                    Text(
                        text = "Диагностика",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

@Composable
fun LiveTelemetryCard(
    rxSpeedBytesPerSec: Long,
    txSpeedBytesPerSec: Long,
    sessionRxBytes: Long,
    sessionTxBytes: Long,
    connectedSinceMs: Long?,
    exitIpInfo: LatencyChecker.ExitIpInfo?,
    isCheckingIp: Boolean,
    onCheckIp: () -> Unit,
    modifier: Modifier = Modifier
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connectedSinceMs) {
        if (connectedSinceMs != null) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1000L)
            }
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_telemetry_card"),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowDownward,
                        contentDescription = "Скорость загрузки",
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = TrafficFormatter.formatSpeed(rxSpeedBytesPerSec),
                        fontSize = 12.sp,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowUpward,
                        contentDescription = "Скорость отдачи",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = TrafficFormatter.formatSpeed(txSpeedBytesPerSec),
                        fontSize = 12.sp,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = "Время сессии",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    val elapsed = if (connectedSinceMs != null) (nowMs - connectedSinceMs).coerceAtLeast(0L) else 0L
                    Text(
                        text = TrafficFormatter.formatDuration(elapsed),
                        fontSize = 12.sp,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Трафик: ${TrafficFormatter.formatBytes(sessionRxBytes + sessionTxBytes)}",
                    fontSize = 11.sp,
                    fontFamily = MonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    onClick = onCheckIp,
                    enabled = !isCheckingIp,
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("exit_ip_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (isCheckingIp) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.8.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Public,
                                contentDescription = "Выходной IP",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        val ipLabel = when {
                            isCheckingIp -> "Проверка IP..."
                            exitIpInfo != null -> {
                                val cc = if (exitIpInfo.countryCode.isNotEmpty()) " (${exitIpInfo.countryCode})" else ""
                                "${exitIpInfo.ip}$cc"
                            }
                            else -> "Проверить IP"
                        }
                        Text(
                            text = ipLabel,
                            fontSize = 11.sp,
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun BottomControlDock(
    vpnState: VlessVpnService.ConnectionStatus,
    routingMode: String,
    onSetMode: (String) -> Unit,
    onToggleConnection: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isRule = routingMode == "RULE"
    val isConnected = vpnState == VlessVpnService.ConnectionStatus.CONNECTED
    val isBusy = vpnState == VlessVpnService.ConnectionStatus.CONNECTING ||
        vpnState == VlessVpnService.ConnectionStatus.DISCONNECTING

    // Quiet, restrained segmented control so the primary CTA remains the single focal accent
    val ruleBg by animateColorAsState(
        targetValue = if (isRule) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        animationSpec = tween(200),
        label = "rule_bg"
    )
    val ruleFg by animateColorAsState(
        targetValue = if (isRule) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(200),
        label = "rule_fg"
    )
    val globalBg by animateColorAsState(
        targetValue = if (!isRule) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        animationSpec = tween(200),
        label = "global_bg"
    )
    val globalFg by animateColorAsState(
        targetValue = if (!isRule) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(200),
        label = "global_fg"
    )

    // 100% MaterialTheme.colorScheme-matched CTA states
    val ctaContainerColor by animateColorAsState(
        targetValue = when {
            isConnected -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f)
            isBusy -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            else -> MaterialTheme.colorScheme.primary
        },
        animationSpec = tween(260),
        label = "cta_bg"
    )
    val ctaContentColor by animateColorAsState(
        targetValue = when {
            isConnected -> MaterialTheme.colorScheme.onSurface
            isBusy -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onPrimary
        },
        animationSpec = tween(260),
        label = "cta_fg"
    )
    val ctaBorderColor by animateColorAsState(
        targetValue = when {
            isConnected -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
            isBusy -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else -> Color.Transparent
        },
        animationSpec = tween(260),
        label = "cta_border"
    )

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val ctaScale by animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "cta_scale"
    )

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Tier 1: Mode summary + clean monochrome-elevated segmented switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp)
                ) {
                    Icon(
                        imageVector = if (isRule) Icons.Default.AltRoute else Icons.Default.Public,
                        contentDescription = "Режим маршрутизации",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "Маршрутизация",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (isRule) "По правилам" else "Весь трафик",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f))
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.16f),
                            RoundedCornerShape(10.dp)
                        )
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(min = 72.dp)
                            .heightIn(min = 36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ruleBg)
                            .then(
                                if (isRule) {
                                    Modifier.border(
                                        1.dp,
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.18f),
                                        RoundedCornerShape(8.dp)
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { onSetMode("RULE") }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("mode_rule_chip"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "RULE",
                            fontSize = 11.sp,
                            fontWeight = if (isRule) FontWeight.Bold else FontWeight.Medium,
                            letterSpacing = 0.4.sp,
                            color = ruleFg
                        )
                    }
                    Box(
                        modifier = Modifier
                            .widthIn(min = 72.dp)
                            .heightIn(min = 36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(globalBg)
                            .then(
                                if (!isRule) {
                                    Modifier.border(
                                        1.dp,
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.18f),
                                        RoundedCornerShape(8.dp)
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { onSetMode("GLOBAL") }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("mode_global_chip"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "GLOBAL",
                            fontSize = 11.sp,
                            fontWeight = if (!isRule) FontWeight.Bold else FontWeight.Medium,
                            letterSpacing = 0.4.sp,
                            color = globalFg
                        )
                    }
                }
            }

            // Tier 2: Clean, cohesive full-width primary M3 Connect button
            Surface(
                onClick = onToggleConnection,
                interactionSource = interactionSource,
                shape = RoundedCornerShape(13.dp),
                color = ctaContainerColor,
                contentColor = ctaContentColor,
                border = if (ctaBorderColor != Color.Transparent) {
                    BorderStroke(1.dp, ctaBorderColor)
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .scale(ctaScale)
                    .testTag("vpn_connect_button")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = ctaContentColor
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.PowerSettingsNew,
                            contentDescription = "Подключить или отключить VPN",
                            tint = if (isConnected) MaterialTheme.colorScheme.secondary else ctaContentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when (vpnState) {
                            VlessVpnService.ConnectionStatus.CONNECTED -> "Отключить"
                            VlessVpnService.ConnectionStatus.CONNECTING -> "Подключение..."
                            VlessVpnService.ConnectionStatus.DISCONNECTING -> "Отключение..."
                            else -> "Подключить"
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.2.sp,
                        color = ctaContentColor
                    )
                }
            }
        }
    }
}

@Composable
fun InfoChip(
    label: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Card(
        modifier = modifier
            .then(
                if (onClick != null) {
                    Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onClick)
                } else {
                    Modifier
                }
            ),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))
    ) {
        Row(
            modifier = Modifier
                .padding(10.dp)
                .heightIn(min = 30.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = label,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = value,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
