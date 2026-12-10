package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.InstalledApp
import com.example.data.RoutingRule
import com.example.data.RulePreset
import com.example.ui.viewmodel.VpnViewModel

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

    val types = listOf(
        RoutingRule.TYPE_DOMAIN,
        RoutingRule.TYPE_GEOSITE,
        RoutingRule.TYPE_GEOIP,
        RoutingRule.TYPE_PROCESS
    )
    var selectedType by remember { mutableStateOf(RoutingRule.TYPE_DOMAIN) }
    var typeDropdownExpanded by remember { mutableStateOf(false) }

    val actions = listOf(RoutingRule.ACTION_PROXY, RoutingRule.ACTION_DIRECT, RoutingRule.ACTION_BLOCK)
    var selectedAction by remember { mutableStateOf(RoutingRule.ACTION_PROXY) }

    if (showAppPickerDialog) {
        AppPickerDialog(
            apps = installedApps,
            isLoading = isLoadingApps,
            onRefresh = { viewModel.loadInstalledApps() },
            onSetAppRule = { pkg, action -> viewModel.setAppRule(pkg, action) },
            onRemoveAppRule = { pkg -> viewModel.removeAppRule(pkg) },
            onBatchSetRules = { pkgs, action -> viewModel.setBatchAppRules(pkgs, action) },
            onSelectForInput = if (appPickerForInput) {
                { pkg ->
                    selectedType = RoutingRule.TYPE_PROCESS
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
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Очистить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text(
            text = "РАЗДЕЛЬНОЕ ТУННЕЛИРОВАНИЕ И ПРАВИЛА",
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.primary,
            letterSpacing = 1.sp
        )
        Text(
            text = "В режиме RULE через VPN направляются только выбранные домены или приложения (остальной трафик идёт напрямую). Изменения применяются автоматически.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp)
        )

        if (routingMode == "GLOBAL") {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .testTag("global_mode_rules_warning"),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Сейчас включён режим GLOBAL — весь трафик идёт через VPN, пользовательские правила не применяются.",
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { viewModel.setRoutingMode("RULE") },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 36.dp)
                            .testTag("switch_to_rule_mode_button")
                    ) {
                        Text(
                            text = "Включить RULE",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Button(
            onClick = {
                appPickerForInput = false
                showAppPickerDialog = true
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("open_app_picker_button"),
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        ) {
            Icon(Icons.Default.Apps, contentDescription = "Список приложений", modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(8.dp))
            val appRulesCount = routingRules.count { it.type == RoutingRule.TYPE_PROCESS }
            Text(
                text = if (appRulesCount > 0) "Выбрать приложения ($appRulesCount в правилах)"
                else "Выбрать приложения из списка",
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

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
                            imageVector = if (isSelected) Icons.Default.Check else Icons.Default.AutoAwesome,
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

        // Notice when Per-App PROXY whitelist and Domain/Geosite rules are combined in RULE mode
        val hasProxyApps = routingRules.any { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY }
        val hasDomainOrGeoRules = routingRules.any { it.type != RoutingRule.TYPE_PROCESS }
        if (routingMode == "RULE" && hasProxyApps && hasDomainOrGeoRules) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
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
                        text = "Активен белый список приложений: через VPN идут только выбранные приложения, а доменные правила действуют внутри их трафика.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Add New Rule Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            )
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "Добавить правило",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1.1f)) {
                        OutlinedCard(
                            onClick = { typeDropdownExpanded = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("rule_type_selector")
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(vertical = 12.dp, horizontal = 10.dp)
                                    .fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = ruleTypeLabel(selectedType),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(
                                    Icons.Default.ArrowDropDown,
                                    contentDescription = "Выбрать тип правила",
                                    modifier = Modifier.size(18.dp)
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
                                        typeDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .weight(1.9f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.15f),
                                RoundedCornerShape(8.dp)
                            ),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        actions.forEach { action ->
                            val isChosen = action == selectedAction
                            val color = when (action) {
                                RoutingRule.ACTION_PROXY -> MaterialTheme.colorScheme.primary
                                RoutingRule.ACTION_DIRECT -> MaterialTheme.colorScheme.secondary
                                else -> MaterialTheme.colorScheme.error
                            }
                            val textColor = when {
                                !isChosen -> MaterialTheme.colorScheme.onSurfaceVariant
                                action == RoutingRule.ACTION_DIRECT -> MaterialTheme.colorScheme.onSecondary
                                action == RoutingRule.ACTION_BLOCK -> MaterialTheme.colorScheme.onError
                                else -> MaterialTheme.colorScheme.onPrimary
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(if (isChosen) color else Color.Transparent)
                                    .clickable { selectedAction = action }
                                    .minimumInteractiveComponentSize()
                                    .padding(horizontal = 4.dp, vertical = 12.dp)
                                    .testTag("rule_action_${action.lowercase()}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = actionLabel(action),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textColor,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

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
                                    RoutingRule.TYPE_GEOIP -> "ru, private"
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
                                    viewModel.addRoutingRule(selectedType, ruleValue, selectedAction)
                                    ruleValue = ""
                                }
                            }
                        ),
                        shape = RoundedCornerShape(8.dp),
                        textStyle = LocalTextStyle.current.copy(fontSize = 14.sp)
                    )

                    Button(
                        onClick = {
                            viewModel.addRoutingRule(selectedType, ruleValue, selectedAction)
                            ruleValue = ""
                        },
                        enabled = ruleValue.isNotBlank(),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("add_rule_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Добавить правило")
                    }
                }

                if (selectedType == RoutingRule.TYPE_PROCESS) {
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

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "АКТИВНЫЕ ПРАВИЛА (${routingRules.size})",
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (routingRules.isNotEmpty()) {
                TextButton(
                    onClick = { showClearConfirm = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("clear_all_rules_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Очистить все", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (routingRules.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Список правил пуст. Добавьте домены или выберите приложения выше.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(routingRules, key = { it.id }) { rule ->
                    RuleItemCard(
                        rule = rule,
                        installedApps = installedApps,
                        onCycleAction = { viewModel.cycleRuleAction(rule) },
                        onDelete = { viewModel.deleteRoutingRule(rule) }
                    )
                }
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

private fun actionLabel(action: String): String = when (action) {
    RoutingRule.ACTION_PROXY -> "VPN"
    RoutingRule.ACTION_DIRECT -> "ОБХОД"
    RoutingRule.ACTION_BLOCK -> "БЛОК"
    else -> action
}

@Composable
fun RuleItemCard(
    rule: RoutingRule,
    installedApps: List<InstalledApp>,
    onCycleAction: () -> Unit = {},
    onDelete: () -> Unit
) {
    val actionColor = when (rule.action) {
        RoutingRule.ACTION_PROXY -> MaterialTheme.colorScheme.primary
        RoutingRule.ACTION_DIRECT -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.error
    }

    val matchedApp = remember(rule, installedApps) {
        if (rule.type == RoutingRule.TYPE_PROCESS) {
            installedApps.find { it.packageName == rule.value }
        } else null
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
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
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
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
                            text = rule.value,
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
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    onClick = onCycleAction,
                    shape = RoundedCornerShape(6.dp),
                    color = actionColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, actionColor.copy(alpha = 0.35f)),
                    modifier = Modifier.testTag("cycle_rule_action_${rule.id}")
                ) {
                    Text(
                        text = actionLabel(rule.action),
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
