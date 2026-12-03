package com.example.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.network.LatencyChecker
import com.example.network.TrafficFormatter
import com.example.vpn.VlessVpnService
import kotlinx.coroutines.delay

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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    onClick = onCheckIp,
                    enabled = !isCheckingIp,
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.testTag("exit_ip_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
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
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.14f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Easy thumb-reach Routing Mode Segmented Switcher
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (routingMode == "RULE") "Режим: По правилам" else "Режим: Глобальный",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                            RoundedCornerShape(10.dp)
                        )
                ) {
                    val isRule = routingMode == "RULE"
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .background(if (isRule) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { onSetMode("RULE") }
                            .minimumInteractiveComponentSize()
                            .padding(vertical = 10.dp)
                            .testTag("mode_rule_chip"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "RULE",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isRule) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .background(if (!isRule) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { onSetMode("GLOBAL") }
                            .minimumInteractiveComponentSize()
                            .padding(vertical = 10.dp)
                            .testTag("mode_global_chip"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "GLOBAL",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (!isRule) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Right: Ergonomic Thumb-Zone Primary Connect Button
            val buttonColor = when (vpnState) {
                VlessVpnService.ConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.secondary
                VlessVpnService.ConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.primary
            }
            val contentColor = when (vpnState) {
                VlessVpnService.ConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.onSecondary
                VlessVpnService.ConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.onPrimaryContainer
                else -> MaterialTheme.colorScheme.onPrimary
            }

            Button(
                onClick = onToggleConnection,
                colors = ButtonDefaults.buttonColors(
                    containerColor = buttonColor,
                    contentColor = contentColor
                ),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier = Modifier
                    .heightIn(min = 58.dp)
                    .testTag("vpn_connect_button")
            ) {
                if (vpnState == VlessVpnService.ConnectionStatus.CONNECTING ||
                    vpnState == VlessVpnService.ConnectionStatus.DISCONNECTING
                ) {
                    val infiniteTransition = rememberInfiniteTransition(label = "spin")
                    val angle by infiniteTransition.animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1200, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart
                        ),
                        label = "spin_angle"
                    )
                    Icon(
                        imageVector = Icons.Default.Sync,
                        contentDescription = "Смена состояния",
                        modifier = Modifier.size(22.dp).rotate(angle)
                    )
                } else {
                    Icon(
                        imageVector = if (vpnState == VlessVpnService.ConnectionStatus.CONNECTED) {
                            Icons.Default.PowerSettingsNew
                        } else {
                            Icons.Default.PlayArrow
                        },
                        contentDescription = "Подключить или отключить VPN",
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = when (vpnState) {
                        VlessVpnService.ConnectionStatus.CONNECTED -> "ОТКЛЮЧИТЬ"
                        VlessVpnService.ConnectionStatus.CONNECTING -> "ЗАПУСК..."
                        VlessVpnService.ConnectionStatus.DISCONNECTING -> "СТОП..."
                        else -> "ПОДКЛЮЧИТЬ"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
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
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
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
