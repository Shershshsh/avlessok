package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import com.example.data.Subscription
import com.example.data.VlessProfile
import com.example.network.TrafficFormatter
import com.example.parser.VlessUrlParser
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TabularNumberTextStyle
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.VlessVpnService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProfilesScreen(
    viewModel: VpnViewModel,
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val allProfiles by viewModel.allProfiles.collectAsStateWithLifecycle()
    val allSubscriptions by viewModel.allSubscriptions.collectAsStateWithLifecycle()
    val refreshingSubscriptionIds by viewModel.refreshingSubscriptionIds.collectAsStateWithLifecycle()
    val selectedProfile by viewModel.selectedProfile.collectAsStateWithLifecycle()
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val vpnState by viewModel.vpnState.collectAsStateWithLifecycle()
    val profileLatencies by viewModel.profileLatencies.collectAsStateWithLifecycle()
    val isPingingAll by viewModel.isPingingAll.collectAsStateWithLifecycle()
    val isImporting by viewModel.isImporting.collectAsStateWithLifecycle()
    val importError by viewModel.importError.collectAsStateWithLifecycle()

    var showImportDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<VlessProfile?>(null) }
    var deletingProfile by remember { mutableStateOf<VlessProfile?>(null) }
    var deletingSubscription by remember { mutableStateOf<Subscription?>(null) }

    Scaffold(
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    viewModel.clearImportError()
                    showImportDialog = true
                },
                icon = { Icon(Icons.Default.Add, contentDescription = "Импортировать профиль или подписку") },
                text = { Text("Добавить ключ") },
                shape = RoundedCornerShape(20.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = 2.dp,
                    pressedElevation = 4.dp,
                    focusedElevation = 2.dp,
                    hoveredElevation = 3.dp
                ),
                modifier = Modifier.testTag("import_profile_fab")
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
        ) {
            Text(
                text = "ПРОФИЛИ ПОДКЛЮЧЕНИЯ",
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp
            )

            Text(
                text = "Поддерживаются VLESS, Hysteria 2 и подписки. Выбор сервера при активном VPN переключает туннель автоматически.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp)
            )

            if (allSubscriptions.isNotEmpty() || allProfiles.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (allSubscriptions.isNotEmpty()) {
                        val isAnySubRefreshing = refreshingSubscriptionIds.isNotEmpty()
                        OutlinedButton(
                            onClick = { viewModel.refreshAllSubscriptions() },
                            enabled = !isAnySubRefreshing,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("refresh_all_subscriptions_button")
                        ) {
                            if (isAnySubRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = "Обновить все подписки",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Подписки",
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (allProfiles.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { viewModel.pingAllProfiles() },
                            enabled = !isPingingAll,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("ping_all_profiles_button")
                        ) {
                            if (isPingingAll) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Speed,
                                    contentDescription = "Проверить пинг всех серверов",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isPingingAll) "Проверка..." else "Пинг всех",
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            val hasReachablePing = remember(profileLatencies) {
                profileLatencies.values.any { it != null }
            }
            if (hasReachablePing && allProfiles.size > 1) {
                FilledTonalButton(
                    onClick = { viewModel.selectFastestProfile() },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .heightIn(min = 48.dp)
                        .testTag("select_fastest_profile_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Выбрать самый быстрый сервер", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }

            if (allProfiles.isEmpty() && allSubscriptions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Нет профилей",
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Нет сохранённых серверов",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Скопируйте ключ vless://, hy2://, ссылку подписки или целое сообщение из Telegram и нажмите кнопку ниже.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = clipboard.primaryClip
                                val clipText = if (clip != null && clip.itemCount > 0) {
                                    clip.getItemAt(0).coerceToText(context)?.toString()?.trim().orEmpty()
                                } else ""
                                if (clipText.isNotEmpty()) {
                                    viewModel.addProfileFromUrl(clipText)
                                } else {
                                    onShowMessage("Буфер обмена пуст — откройте «Добавить ключ».")
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("empty_paste_profile_button")
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Вставить ключ из буфера", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 84.dp)
                ) {
                    if (allSubscriptions.isNotEmpty()) {
                        item(key = "subscriptions_header") {
                            Text(
                                text = "ПОДПИСКИ (${allSubscriptions.size})",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                letterSpacing = 0.8.sp
                            )
                        }

                        items(allSubscriptions, key = { "sub_${it.id}" }) { subscription ->
                            SubscriptionCard(
                                subscription = subscription,
                                isRefreshing = subscription.id in refreshingSubscriptionIds,
                                onRefresh = { viewModel.refreshSubscription(subscription) },
                                onDelete = { deletingSubscription = subscription }
                            )
                        }

                        if (allProfiles.isNotEmpty()) {
                            item(key = "servers_header") {
                                Text(
                                    text = "СЕРВЕРЫ (${allProfiles.size})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    letterSpacing = 0.8.sp,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }
                    }

                    items(allProfiles, key = { it.id }) { profile ->
                        val isSelected = profile.id == selectedProfile?.id
                        val isConnectedActive = vpnState == VlessVpnService.ConnectionStatus.CONNECTED &&
                            activeProfile?.id == profile.id
                        val hasLatencyEntry = profileLatencies.containsKey(profile.id)
                        val latencyMs = profileLatencies[profile.id]

                        ProfileItemCard(
                            profile = profile,
                            isSelected = isSelected,
                            isConnectedActive = isConnectedActive,
                            hasLatencyEntry = hasLatencyEntry,
                            latencyMs = latencyMs,
                            onSelect = { viewModel.selectProfile(profile.id) },
                            onCopy = {
                                val profileUrl = VlessUrlParser.toUrl(profile)
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("vpn_profile", profileUrl))
                                onShowMessage("Ссылка профиля скопирована")
                            },
                            onEdit = { editingProfile = profile },
                            onDelete = { deletingProfile = profile }
                        )
                    }
                }
            }
        }

        if (showImportDialog) {
            ImportProfileDialog(
                isImporting = isImporting,
                errorMessage = importError,
                onClearError = { viewModel.clearImportError() },
                onImport = { text ->
                    viewModel.addProfileFromUrl(text) {
                        showImportDialog = false
                    }
                },
                onImportWithSubName = { text, subName ->
                    viewModel.addProfileFromUrl(text, customSubName = subName) {
                        showImportDialog = false
                    }
                },
                onDismiss = {
                    viewModel.clearImportError()
                    showImportDialog = false
                }
            )
        }

        editingProfile?.let { target ->
            EditProfileDialog(
                profile = target,
                onSave = { form ->
                    viewModel.updateProfile(
                        original = target,
                        name = form.name,
                        server = form.server,
                        port = form.port,
                        uuid = form.uuid,
                        type = form.type,
                        security = form.security,
                        sni = form.sni,
                        pbk = form.pbk,
                        path = form.path,
                        host = form.host,
                        serviceName = form.serviceName,
                        xhttpMode = form.xhttpMode,
                        fp = form.fp,
                        sid = form.sid,
                        flow = form.flow,
                        alpn = form.alpn,
                        allowInsecure = form.allowInsecure,
                        spiderX = form.spiderX,
                        extra = form.extra,
                        protocol = form.protocol,
                        obfsType = form.obfsType,
                        obfsPassword = form.obfsPassword,
                        upMbps = form.upMbps,
                        downMbps = form.downMbps,
                        mport = form.mport,
                        encryption = form.encryption,
                        pqv = form.pqv
                    )
                    editingProfile = null
                },
                onDismiss = { editingProfile = null }
            )
        }

        deletingProfile?.let { target ->
            AlertDialog(
                onDismissRequest = { deletingProfile = null },
                title = { Text("Удалить профиль?") },
                text = { Text("Профиль «${target.name}» (${target.server}:${target.port}) будет удалён без возможности восстановления.") },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.deleteProfile(target)
                            deletingProfile = null
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("confirm_delete_profile_button")
                    ) {
                        Text("Удалить")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { deletingProfile = null },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Отмена")
                    }
                }
            )
        }

        deletingSubscription?.let { target ->
            AlertDialog(
                onDismissRequest = { deletingSubscription = null },
                title = { Text("Удалить подписку?") },
                text = {
                    Text(
                        "Подписка «${target.name}» и все загруженные из неё серверы (${target.profileCount}) будут удалены. Профили, добавленные вручную, сохранятся."
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.deleteSubscription(target)
                            deletingSubscription = null
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("confirm_delete_sub_button")
                    ) {
                        Text("Удалить")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { deletingSubscription = null },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Отмена")
                    }
                }
            )
        }
    }
}

@Composable
private fun SubscriptionCard(
    subscription: Subscription,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onDelete: () -> Unit
) {
    val expiryLabel = remember(subscription.expireEpochSec) {
        if (subscription.expireEpochSec > 0L) {
            SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
                .format(Date(subscription.expireEpochSec * 1000L))
        } else {
            null
        }
    }
    val updatedLabel = remember(subscription.lastUpdatedMs) {
        if (subscription.lastUpdatedMs > 0L) {
            SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
                .format(Date(subscription.lastUpdatedMs))
        } else {
            null
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("subscription_card_${subscription.id}"),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.RssFeed,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = subscription.name,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = "${subscription.profileCount} узл.",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !isRefreshing,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("refresh_sub_${subscription.id}")
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Обновить подписку",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = onDelete,
                        enabled = !isRefreshing,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("delete_sub_${subscription.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Удалить подписку",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (subscription.hasTrafficQuota) {
                LinearProgressIndicator(
                    progress = { subscription.usageFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
            }

            val metaParts = buildList {
                if (subscription.hasTrafficQuota) {
                    add("${TrafficFormatter.formatBytes(subscription.usedBytes)} / ${TrafficFormatter.formatBytes(subscription.totalBytes)}")
                }
                if (expiryLabel != null) {
                    add("До $expiryLabel")
                }
                if (updatedLabel != null) {
                    add("Обн. $updatedLabel")
                }
            }
            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts.joinToString(" • "),
                    style = TabularNumberTextStyle,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun ProfileItemCard(
    profile: VlessProfile,
    isSelected: Boolean,
    isConnectedActive: Boolean = false,
    hasLatencyEntry: Boolean,
    latencyMs: Long?,
    onSelect: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    val cardBg = if (isSelected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface
    val badgeTint = if (profile.isHysteria2) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() }
            .testTag("profile_card_${profile.id}"),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = isSelected,
                onClick = onSelect,
                colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.primary)
            )

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = profile.name,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    if (isConnectedActive) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.tertiaryContainer)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .testTag("active_profile_badge_${profile.id}")
                        ) {
                            Text(
                                text = "АКТИВЕН",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(badgeTint.copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = profile.protocolBadge,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = badgeTint
                        )
                    }

                    if (hasLatencyEntry) {
                        val badgeColor = when {
                            latencyMs == null -> MaterialTheme.colorScheme.error
                            latencyMs < 120L -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.secondary
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(badgeColor.copy(alpha = 0.14f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = latencyMs?.let { "$it мс" } ?: "Таймаут",
                                style = TabularNumberTextStyle,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = badgeColor
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                val portSuffix = if (profile.isHysteria2 && profile.mport.isNotBlank()) {
                    "${profile.port} (${profile.mport})"
                } else {
                    profile.port.toString()
                }
                Text(
                    text = "${profile.server}:$portSuffix • ${profile.security.uppercase()} • ${profile.coreEngineLabel}",
                    fontSize = 11.sp,
                    fontFamily = MonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("profile_menu_${profile.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Действия профиля",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Копировать ссылку") },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onCopy()
                        },
                        modifier = Modifier.testTag("copy_profile_${profile.id}")
                    )
                    DropdownMenuItem(
                        text = { Text("Редактировать") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        },
                        modifier = Modifier.testTag("edit_profile_${profile.id}")
                    )
                    DropdownMenuItem(
                        text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("delete_profile_${profile.id}")
                    )
                }
            }
        }
    }
}
