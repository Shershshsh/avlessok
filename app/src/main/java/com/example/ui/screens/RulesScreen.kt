package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppDependencyResolver
import com.example.data.InstalledApp
import com.example.data.RoutingRule
import com.example.data.RulePreset
import com.example.ui.viewmodel.VpnViewModel

enum class RuleCategoryFilter(val label: String, val testTag: String) {
    ALL("Все", "rules_filter_all"),
    APPS("Приложения", "rules_filter_apps"),
    DOMAINS("Домены", "rules_filter_domains"),
    IP("IP", "rules_filter_ip")
}

private val IPV4_OR_CIDR_REGEX = Regex(
    "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(/([0-9]|[1-2][0-9]|3[0-2]))?$"
)

fun classifyRuleCategory(rule: RoutingRule): RuleCategoryFilter {
    return when (rule.type) {
        RoutingRule.TYPE_PROCESS -> RuleCategoryFilter.APPS
        RoutingRule.TYPE_GEOIP -> RuleCategoryFilter.IP
        RoutingRule.TYPE_GEOSITE -> RuleCategoryFilter.DOMAINS
        RoutingRule.TYPE_DOMAIN -> {
            val v = rule.value.trim()
            val isIpLiteral = IPV4_OR_CIDR_REGEX.matches(v) ||
                v.contains(':') ||
                v.startsWith("ip:", ignoreCase = true) ||
                v.startsWith("cidr:", ignoreCase = true)
            if (isIpLiteral) RuleCategoryFilter.IP else RuleCategoryFilter.DOMAINS
        }
        else -> RuleCategoryFilter.DOMAINS
    }
}

fun filterRoutingRules(
    rules: List<RoutingRule>,
    category: RuleCategoryFilter,
    query: String,
    installedApps: List<InstalledApp>
): List<RoutingRule> {
    val trimmedQuery = query.trim().lowercase()
    val appNamesByPkg = if (trimmedQuery.isEmpty()) {
        emptyMap()
    } else {
        installedApps.associate { it.packageName to it.name.lowercase() }
    }

    return rules.filter { rule ->
        val matchesCategory = category == RuleCategoryFilter.ALL || classifyRuleCategory(rule) == category
        if (!matchesCategory) return@filter false
        if (trimmedQuery.isEmpty()) return@filter true

        val matchesValue = rule.value.lowercase().contains(trimmedQuery)
        val matchesType = ruleTypeLabel(rule.type).lowercase().contains(trimmedQuery)
        val matchesAppName = rule.type == RoutingRule.TYPE_PROCESS &&
            (appNamesByPkg[rule.value]?.contains(trimmedQuery) == true)
        matchesValue || matchesType || matchesAppName
    }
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

    var showAppPickerDialog by remember { mutableStateOf(false) }
    var appPickerForInput by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    var ruleValue by remember { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf(RuleCategoryFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isSearchExpanded by rememberSaveable { mutableStateOf(false) }

    val types = listOf(
        RoutingRule.TYPE_DOMAIN,
        RoutingRule.TYPE_GEOSITE,
        RoutingRule.TYPE_GEOIP,
        RoutingRule.TYPE_PROCESS
    )
    var selectedType by remember { mutableStateOf(RoutingRule.TYPE_DOMAIN) }
    var typeDropdownExpanded by remember { mutableStateOf(false) }
    var isBlockMode by remember { mutableStateOf(false) }

    val canUseBlock = selectedType == RoutingRule.TYPE_DOMAIN || selectedType == RoutingRule.TYPE_GEOSITE
    val effectiveAction = if (canUseBlock && isBlockMode) RoutingRule.ACTION_BLOCK else RoutingRule.ACTION_PROXY

    val proxyAppsCount = remember(routingRules) {
        routingRules.count { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY }
    }

    val categoryCounts = remember(routingRules) {
        val apps = routingRules.count { classifyRuleCategory(it) == RuleCategoryFilter.APPS }
        val domains = routingRules.count { classifyRuleCategory(it) == RuleCategoryFilter.DOMAINS }
        val ips = routingRules.count { classifyRuleCategory(it) == RuleCategoryFilter.IP }
        mapOf(
            RuleCategoryFilter.ALL to routingRules.size,
            RuleCategoryFilter.APPS to apps,
            RuleCategoryFilter.DOMAINS to domains,
            RuleCategoryFilter.IP to ips
        )
    }

    val filteredRules = remember(routingRules, selectedCategory, searchQuery, installedApps) {
        filterRoutingRules(routingRules, selectedCategory, searchQuery, installedApps)
    }

    if (showAppPickerDialog) {
        AppPickerDialog(
            apps = installedApps,
            isLoading = isLoadingApps,
            onRefresh = { viewModel.loadInstalledApps() },
            onSetAppRule = { pkg, action -> viewModel.setAppRule(pkg, action) },
            onRemoveAppRule = { pkg -> viewModel.removeAppRule(pkg) },
            onClearAllApps = { viewModel.clearAppRules() },
            onSelectForInput = if (appPickerForInput) {
                { pkg ->
                    selectedType = RoutingRule.TYPE_PROCESS
                    isBlockMode = false
                    ruleValue = pkg
                }
            } else {
                null
            },
            onDismiss = { showAppPickerDialog = false }
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Очистить все правила?") },
            text = { Text("Будут удалены все ${routingRules.size} правил(а) маршрутизации, включая выбранные приложения и пресеты.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearAllRoutingRules()
                        selectedCategory = RuleCategoryFilter.ALL
                        searchQuery = ""
                        isSearchExpanded = false
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Очистить")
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
        item(key = "header") {
            Column {
                Text(
                    text = "МАРШРУТИЗАЦИЯ ЧЕРЕЗ VPN",
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                    letterSpacing = 1.sp
                )
                Text(
                    text = "По умолчанию всё идёт напрямую. Отметьте ниже только те сервисы, домены или приложения, которые должны работать через VPN.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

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
                            text = "Сейчас включён режим «Весь трафик» — список правил не используется.",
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
                                text = "По правилам",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        item(key = "app_picker_button") {
            Button(
                onClick = {
                    appPickerForInput = false
                    showAppPickerDialog = true
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("open_app_picker_button"),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            ) {
                Icon(Icons.Default.Apps, contentDescription = "Список приложений", modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (proxyAppsCount > 0) "Приложения через VPN ($proxyAppsCount)"
                    else "Выбрать приложения для VPN",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
            }
        }

        item(key = "presets_row") {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(RulePreset.entries) { preset ->
                    val isSelected = activePresets.contains(preset)
                    val isBlock = preset.action == RoutingRule.ACTION_BLOCK
                    FilterChip(
                        selected = isSelected,
                        onClick = { viewModel.toggleRulePreset(preset) },
                        label = {
                            Text(
                                text = preset.title,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = when {
                                    isSelected -> Icons.Default.Check
                                    isBlock -> Icons.Default.Block
                                    else -> Icons.Default.AutoAwesome
                                },
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = if (isBlock) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            selectedLabelColor = if (isBlock) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
                            selectedLeadingIconColor = if (isBlock) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.testTag("preset_${preset.name.lowercase()}")
                    )
                }
            }
        }

        if (routingMode == "RULE" && proxyAppsCount > 0) {
            item(key = "per_app_notice") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("per_app_whitelist_notice"),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Через VPN работают только выбранные приложения ($proxyAppsCount). Чтобы пресеты сайтов работали во всех браузерах, сбросьте выбор приложений.",
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { viewModel.clearAppRules() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("clear_app_rules_button")
                        ) {
                            Text("Сбросить", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item(key = "add_rule_card") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (effectiveAction == RoutingRule.ACTION_BLOCK) "Заблокировать домен" else "Добавить в VPN",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = if (effectiveAction == RoutingRule.ACTION_BLOCK) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        Box {
                            OutlinedCard(
                                onClick = { typeDropdownExpanded = true },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("rule_type_selector")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .padding(vertical = 6.dp, horizontal = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = ruleTypeLabel(selectedType),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Icon(
                                        Icons.Default.ArrowDropDown,
                                        contentDescription = "Выбрать тип правила",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            DropdownMenu(
                                expanded = typeDropdownExpanded,
                                onDismissRequest = { typeDropdownExpanded = false }
                            ) {
                                types.forEach { type ->
                                    DropdownMenuItem(
                                        text = { Text(ruleTypeLabel(type), fontSize = 13.sp) },
                                        onClick = {
                                            selectedType = type
                                            if (type != RoutingRule.TYPE_DOMAIN && type != RoutingRule.TYPE_GEOSITE) {
                                                isBlockMode = false
                                            }
                                            typeDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = ruleValue,
                            onValueChange = { ruleValue = it },
                            placeholder = {
                                Text(
                                    text = when (selectedType) {
                                        RoutingRule.TYPE_DOMAIN -> "example.com или 185.60.216.0/22"
                                        RoutingRule.TYPE_GEOSITE -> "category-ads-all"
                                        RoutingRule.TYPE_GEOIP -> "ru, us"
                                        else -> "org.telegram.messenger"
                                    },
                                    fontSize = 13.sp
                                )
                            },
                            trailingIcon = {
                                if (selectedType == RoutingRule.TYPE_PROCESS) {
                                    IconButton(onClick = {
                                        appPickerForInput = true
                                        showAppPickerDialog = true
                                    }) {
                                        Icon(
                                            Icons.Default.Apps,
                                            contentDescription = "Выбрать приложение из списка",
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("rule_value_input"),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (ruleValue.isNotBlank()) {
                                        viewModel.addRoutingRule(selectedType, ruleValue, effectiveAction)
                                        ruleValue = ""
                                    }
                                }
                            ),
                            shape = RoundedCornerShape(14.dp),
                            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp)
                        )

                        Button(
                            onClick = {
                                viewModel.addRoutingRule(selectedType, ruleValue, effectiveAction)
                                ruleValue = ""
                            },
                            enabled = ruleValue.isNotBlank(),
                            colors = if (effectiveAction == RoutingRule.ACTION_BLOCK) {
                                ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                )
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .height(56.dp)
                                .testTag("add_rule_button")
                        ) {
                            Icon(
                                imageVector = if (effectiveAction == RoutingRule.ACTION_BLOCK) Icons.Default.Block else Icons.Default.Add,
                                contentDescription = if (effectiveAction == RoutingRule.ACTION_BLOCK) "Заблокировать правило" else "Добавить правило в VPN"
                            )
                        }
                    }

                    if (canUseBlock) {
                        Spacer(modifier = Modifier.height(8.dp))
                        FilterChip(
                            selected = isBlockMode,
                            onClick = { isBlockMode = !isBlockMode },
                            label = {
                                Text(
                                    text = "Блокировать вместо VPN (реклама/трекеры)",
                                    fontSize = 11.sp
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isBlockMode) Icons.Default.Check else Icons.Default.Block,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer,
                                selectedLeadingIconColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.testTag("rule_block_toggle")
                        )
                    } else if (selectedType == RoutingRule.TYPE_PROCESS) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                appPickerForInput = true
                                showAppPickerDialog = true
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Apps, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Выбрать из установленных приложений...", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Active rules header + category filter tabs + search
        item(key = "active_rules_controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "АКТИВНЫЕ ПРАВИЛА (${routingRules.size})",
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        letterSpacing = 0.6.sp
                    )
                    if (routingRules.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    if (isSearchExpanded && searchQuery.isNotEmpty()) {
                                        searchQuery = ""
                                    }
                                    isSearchExpanded = !isSearchExpanded
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("rules_search_toggle")
                            ) {
                                Icon(
                                    imageVector = if (isSearchExpanded) Icons.Default.Close else Icons.Default.Search,
                                    contentDescription = if (isSearchExpanded) "Закрыть поиск правил" else "Поиск по правилам",
                                    tint = if (isSearchExpanded || searchQuery.isNotEmpty()) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            TextButton(
                                onClick = { showClearConfirm = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("clear_all_rules_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteSweep,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Очистить все", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                if (routingRules.isNotEmpty()) {
                    // Category Filter Tabs: Все / Приложения / Домены / IP
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rules_category_tabs")
                    ) {
                        items(RuleCategoryFilter.entries) { category ->
                            val count = categoryCounts[category] ?: 0
                            val isSelected = selectedCategory == category
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedCategory = category },
                                label = {
                                    Text(
                                        text = "${category.label} ($count)",
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag(category.testTag)
                            )
                        }
                    }

                    // Expandable Search Bar (auto-visible when toggled or when query is active)
                    AnimatedVisibility(visible = isSearchExpanded || searchQuery.isNotEmpty()) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = {
                                Text(
                                    text = "Поиск по приложениям, доменам или IP...",
                                    fontSize = 13.sp
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier.testTag("rules_search_clear")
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
                            shape = RoundedCornerShape(10.dp),
                            textStyle = LocalTextStyle.current.copy(fontSize = 13.sp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("rules_search_input")
                        )
                    }
                }
            }
        }

        if (routingRules.isEmpty()) {
            item(key = "empty_rules") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Сейчас весь трафик идёт напрямую.\nВключите пресет выше или добавьте домен/приложение для VPN.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else if (filteredRules.isEmpty()) {
            item(key = "empty_filtered_rules") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp)
                        .testTag("rules_empty_filter_state"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (searchQuery.isNotBlank()) {
                            "По запросу «${searchQuery.trim()}» ничего не найдено."
                        } else {
                            "В категории «${selectedCategory.label}» пока нет правил."
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    OutlinedButton(
                        onClick = {
                            selectedCategory = RuleCategoryFilter.ALL
                            searchQuery = ""
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("reset_rules_filter_button")
                    ) {
                        Text("Показать все правила", fontSize = 12.sp)
                    }
                }
            }
        } else {
            items(filteredRules, key = { it.id }) { rule ->
                RuleItemCard(
                    rule = rule,
                    installedApps = installedApps,
                    onDelete = { viewModel.deleteRoutingRule(rule) }
                )
            }
        }
    }
}

private fun ruleTypeLabel(type: String): String = when (type) {
    RoutingRule.TYPE_DOMAIN -> "ДОМЕН"
    RoutingRule.TYPE_GEOSITE -> "GEOSITE"
    RoutingRule.TYPE_GEOIP -> "GEOIP"
    RoutingRule.TYPE_PROCESS -> "ПРИЛОЖ."
    else -> type
}

private fun actionBadgeLabel(action: String): String = when (action) {
    RoutingRule.ACTION_PROXY -> "VPN"
    RoutingRule.ACTION_BLOCK -> "БЛОК"
    else -> "НАПРЯМУЮ"
}

@Composable
fun RuleItemCard(
    rule: RoutingRule,
    installedApps: List<InstalledApp>,
    onDelete: () -> Unit
) {
    val actionColor = when (rule.action) {
        RoutingRule.ACTION_PROXY -> MaterialTheme.colorScheme.primary
        RoutingRule.ACTION_BLOCK -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.secondary
    }

    val matchedApp = remember(rule, installedApps) {
        if (rule.type == RoutingRule.TYPE_PROCESS) {
            installedApps.find { it.packageName == rule.value }
        } else null
    }
    val companionHint = remember(rule) {
        if (rule.type == RoutingRule.TYPE_PROCESS) {
            AppDependencyResolver.companionSummaryLabel(rule.value)
        } else null
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = ruleTypeLabel(rule.type),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                if (matchedApp != null) {
                    AppIconView(drawable = matchedApp.icon, modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                }

                Column(modifier = Modifier.weight(1f)) {
                    if (matchedApp != null) {
                        Text(
                            text = matchedApp.name,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (companionHint != null) "${rule.value} • $companionHint" else rule.value,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            text = rule.value,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (companionHint != null) {
                            Text(
                                text = companionHint,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = actionColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, actionColor.copy(alpha = 0.35f)),
                    modifier = Modifier.testTag("rule_badge_${rule.id}")
                ) {
                    Text(
                        text = actionBadgeLabel(rule.action),
                        color = actionColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("delete_rule_${rule.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Удалить правило",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
