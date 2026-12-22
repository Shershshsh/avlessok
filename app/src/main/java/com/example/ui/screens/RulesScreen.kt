package com.example.ui.screens

import android.graphics.drawable.Drawable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppDependencyResolver
import com.example.data.InstalledApp
import com.example.data.RoutingRule
import com.example.data.RulePreset
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.VpnViewModel

enum class AppListFilter(val label: String, val testTag: String) {
    ALL("Все", "apps_filter_all"),
    PROXY("В VPN", "apps_filter_proxy"),
    USER("Пользовательские", "apps_filter_user")
}

fun filterInstalledApps(
    apps: List<InstalledApp>,
    filter: AppListFilter,
    query: String
): List<InstalledApp> {
    val trimmed = query.trim()
    val filtered = apps.filter { app ->
        val matchesQuery = trimmed.isEmpty() ||
            app.name.contains(trimmed, ignoreCase = true) ||
            app.packageName.contains(trimmed, ignoreCase = true)
        if (!matchesQuery) return@filter false

        // Active search always searches across all launchable apps so pre-installed apps
        // like Gemini, Chrome, or YouTube are found immediately regardless of filter chip.
        if (trimmed.isNotEmpty()) return@filter true

        when (filter) {
            AppListFilter.ALL -> true
            AppListFilter.PROXY -> app.currentAction == RoutingRule.ACTION_PROXY
            AppListFilter.USER -> !app.isSystemApp
        }
    }

    // Keep enabled VPN apps pinned near the top for instant visibility, then alphabetical.
    return filtered.sortedWith(
        compareByDescending<InstalledApp> { it.currentAction == RoutingRule.ACTION_PROXY }
            .thenBy { it.name.lowercase() }
    )
}

@Composable
fun RulesScreen(
    viewModel: VpnViewModel,
    modifier: Modifier = Modifier
) {
    val routingRules by viewModel.routingRules.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val isLoadingApps by viewModel.isLoadingApps.collectAsStateWithLifecycle()
    val activePresets by viewModel.activePresets.collectAsStateWithLifecycle()
    val routingMode by viewModel.routingMode.collectAsStateWithLifecycle()

    var selectedFilter by rememberSaveable { mutableStateOf(AppListFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }

    // Ensure manually-added or preset-stored package rules always appear even if the launcher query returned none
    val displayApps = remember(installedApps, routingRules) {
        val byPkg = installedApps.associateBy { it.packageName }.toMutableMap()
        routingRules
            .filter { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY }
            .forEach { rule ->
                if (!byPkg.containsKey(rule.value)) {
                    byPkg[rule.value] = InstalledApp(
                        packageName = rule.value,
                        name = rule.value,
                        icon = null,
                        isSystemApp = false,
                        currentAction = RoutingRule.ACTION_PROXY
                    )
                }
            }
        byPkg.values.toList()
    }

    val proxyCount = remember(displayApps) {
        displayApps.count { it.currentAction == RoutingRule.ACTION_PROXY }
    }
    val userCount = remember(displayApps) {
        displayApps.count { !it.isSystemApp }
    }
    val filteredApps = remember(displayApps, selectedFilter, searchQuery) {
        filterInstalledApps(displayApps, selectedFilter, searchQuery)
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Снять выбор со всех приложений?") },
            text = {
                Text("Все выбранные приложения ($proxyCount) будут отключены от VPN, и трафик в режиме «Приложения» пойдёт напрямую.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearAppRules()
                        selectedFilter = AppListFilter.ALL
                        searchQuery = ""
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_clear_apps_button")
                ) {
                    Text("Снять все")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Отмена")
                }
            }
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Header with refresh & clear actions
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ПРИЛОЖЕНИЯ ЧЕРЕЗ VPN",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                        letterSpacing = 1.sp
                    )
                    Text(
                        text = "Отметьте приложения, которые должны работать через VPN — остальные пойдут напрямую.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                IconButton(
                    onClick = { viewModel.loadInstalledApps() },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("refresh_apps_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Обновить список приложений",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // 2. GLOBAL mode banner
        if (routingMode == "GLOBAL") {
            item(key = "global_warning") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("global_mode_rules_warning"),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Сейчас включён режим «Весь трафик» — выбор приложений не используется.",
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { viewModel.setRoutingMode("RULE") },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("switch_to_rule_mode_button")
                        ) {
                            Text(
                                text = "Приложения",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // 3. One-tap App Presets
        item(key = "presets_row") {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("app_presets_row")
            ) {
                items(RulePreset.entries) { preset ->
                    val isSelected = activePresets.contains(preset)
                    FilterChip(
                        selected = isSelected,
                        onClick = { viewModel.toggleRulePreset(preset) },
                        label = {
                            Text(
                                text = preset.title,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isSelected) Icons.Default.Check else Icons.Default.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.testTag("preset_${preset.name.lowercase()}")
                    )
                }
            }
        }

        // 4. Inline Search Bar
        item(key = "search_bar") {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = "Поиск по названию или пакету...",
                        fontSize = 13.sp
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Поиск приложений",
                        modifier = Modifier.size(20.dp)
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier.testTag("app_search_clear")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Очистить поиск",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                textStyle = LocalTextStyle.current.copy(fontSize = 14.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("app_search_input")
            )
        }

        // 5. Filter Chips + Clear All button
        item(key = "filter_controls") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("apps_filter_tabs")
                ) {
                    items(AppListFilter.entries) { filter ->
                        val count = when (filter) {
                            AppListFilter.ALL -> displayApps.size
                            AppListFilter.PROXY -> proxyCount
                            AppListFilter.USER -> userCount
                        }
                        val isSelected = selectedFilter == filter
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedFilter = filter },
                            label = {
                                Text(
                                    text = "${filter.label} ($count)",
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag(filter.testTag)
                        )
                    }
                }

                if (proxyCount > 0) {
                    TextButton(
                        onClick = { showClearConfirm = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clear_app_rules_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Сбросить",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        // 6. Apps List / Loading / Empty states
        when {
            isLoadingApps && displayApps.isEmpty() -> {
                item(key = "loading_apps") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp))
                            Text(
                                text = "Загрузка установленных приложений...",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            filteredApps.isEmpty() -> {
                item(key = "empty_apps") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp)
                            .testTag("apps_empty_state"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = when {
                                searchQuery.isNotBlank() ->
                                    "По запросу «${searchQuery.trim()}» ничего не найдено."
                                selectedFilter == AppListFilter.PROXY ->
                                    "Пока не выбрано ни одного приложения.\nВключите пресет выше или отметьте нужные приложения в списке «Все»."
                                else ->
                                    "Приложения не найдены."
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        if (searchQuery.isNotBlank() || selectedFilter != AppListFilter.ALL) {
                            OutlinedButton(
                                onClick = {
                                    selectedFilter = AppListFilter.ALL
                                    searchQuery = ""
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("reset_apps_filter_button")
                            ) {
                                Text("Показать все приложения", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            else -> {
                items(filteredApps, key = { it.packageName }) { app ->
                    val isInVpn = app.currentAction == RoutingRule.ACTION_PROXY
                    AppRowItem(
                        app = app,
                        isInVpn = isInVpn,
                        onToggleVpn = { enabled ->
                            if (enabled) {
                                viewModel.setAppRule(app.packageName, RoutingRule.ACTION_PROXY)
                            } else {
                                viewModel.removeAppRule(app.packageName)
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun AppRowItem(
    app: InstalledApp,
    isInVpn: Boolean,
    onToggleVpn: (Boolean) -> Unit
) {
    val companionHint = remember(app.packageName) {
        AppDependencyResolver.companionSummaryLabel(app.packageName)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggleVpn(!isInVpn) }
            .testTag("app_row_${app.packageName}"),
        shape = RoundedCornerShape(18.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isInVpn) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isInVpn) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outline
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIconView(
                drawable = app.icon,
                modifier = Modifier.size(38.dp)
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.name,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = app.packageName,
                    fontSize = 11.sp,
                    fontFamily = MonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (companionHint != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = companionHint,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Switch(
                checked = isInVpn,
                onCheckedChange = onToggleVpn,
                modifier = Modifier.testTag("app_switch_${app.packageName}")
            )
        }
    }
}

@Composable
fun AppIconView(drawable: Drawable?, modifier: Modifier = Modifier) {
    val bitmap = remember(drawable) {
        drawable?.let {
            try {
                val w = if (it.intrinsicWidth > 0) it.intrinsicWidth.coerceIn(48, 144) else 96
                val h = if (it.intrinsicHeight > 0) it.intrinsicHeight.coerceIn(48, 144) else 96
                it.toBitmap(w, h).asImageBitmap()
            } catch (_: Exception) {
                null
            }
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = modifier.clip(RoundedCornerShape(10.dp))
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Android,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
