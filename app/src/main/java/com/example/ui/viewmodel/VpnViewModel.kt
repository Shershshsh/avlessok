package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.VpnService
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.*
import com.example.log.VpnLogger
import com.example.network.LatencyChecker
import com.example.network.SubscriptionFetcher
import com.example.parser.VlessUrlParser
import com.example.vpn.VlessVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class VpnViewModel(
    application: Application,
    private val profileRepository: VlessProfileRepository,
    private val routingRepository: RoutingRuleRepository,
    private val preferencesRepository: VlessPreferencesRepository
) : AndroidViewModel(application) {

    // Connection Info Streams mapped directly from VlessVpnService
    val vpnState: StateFlow<VlessVpnService.ConnectionStatus> = VlessVpnService.vpnState
    val activeProfile: StateFlow<VlessProfile?> = VlessVpnService.activeProfile

    // Diagnostics Streams mapped directly from VlessVpnService
    val lastGeneratedConfig: StateFlow<String> = VlessVpnService.lastGeneratedConfig
    val singBoxPid: StateFlow<Int> = VlessVpnService.singBoxPid
    val singBoxLastOutput: StateFlow<String> = VlessVpnService.singBoxLastOutput
    val singBoxOutputLog: StateFlow<List<String>> = VlessVpnService.singBoxOutputLog
    val singBoxVersion: StateFlow<String> = VlessVpnService.singBoxVersion
    val tunFd: StateFlow<Int> = VlessVpnService.tunFd

    // Database Reactive Streams
    val allProfiles: StateFlow<List<VlessProfile>> = profileRepository.allProfiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedProfile: StateFlow<VlessProfile?> = profileRepository.selectedProfile
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val routingRules: StateFlow<List<RoutingRule>> = routingRepository.allRules
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val logs: StateFlow<List<String>> = VpnLogger.logsFlow

    // Persistent Settings (DataStore)
    val settings: StateFlow<VpnSettings> = preferencesRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, VpnSettings())

    val routingMode: StateFlow<String> = settings.map { it.routingMode }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "RULE")

    val dnsLeakEnabled: StateFlow<Boolean> = settings.map { it.dnsLeakProtection }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    val blockIpv6Enabled: StateFlow<Boolean> = settings.map { it.blockIpv6 }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    // Real-time traffic & session telemetry
    val rxSpeedBytesPerSec: StateFlow<Long> = VlessVpnService.rxSpeedBytesPerSec
    val txSpeedBytesPerSec: StateFlow<Long> = VlessVpnService.txSpeedBytesPerSec
    val sessionRxBytes: StateFlow<Long> = VlessVpnService.sessionRxBytes
    val sessionTxBytes: StateFlow<Long> = VlessVpnService.sessionTxBytes
    val connectedSinceMs: StateFlow<Long?> = VlessVpnService.connectedSinceMs

    // Real Latency & Exit IP measurement state
    private val _latencyMs = MutableStateFlow<Long?>(null)
    val latencyMs: StateFlow<Long?> = _latencyMs.asStateFlow()

    private val _isPinging = MutableStateFlow(false)
    val isPinging: StateFlow<Boolean> = _isPinging.asStateFlow()

    private val _exitIpInfo = MutableStateFlow<LatencyChecker.ExitIpInfo?>(null)
    val exitIpInfo: StateFlow<LatencyChecker.ExitIpInfo?> = _exitIpInfo.asStateFlow()

    private val _isCheckingIp = MutableStateFlow(false)
    val isCheckingIp: StateFlow<Boolean> = _isCheckingIp.asStateFlow()

    // Per-profile latency map on Profiles screen
    private val _profileLatencies = MutableStateFlow<Map<Long, Long?>>(emptyMap())
    val profileLatencies: StateFlow<Map<Long, Long?>> = _profileLatencies.asStateFlow()

    private val _isPingingAll = MutableStateFlow(false)
    val isPingingAll: StateFlow<Boolean> = _isPingingAll.asStateFlow()

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    // Installed Applications management for Per-App routing rules
    private val _rawInstalledApps = MutableStateFlow<List<InstalledApp>>(emptyList())
    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    val installedApps: StateFlow<List<InstalledApp>> = combine(_rawInstalledApps, routingRules) { apps, rules ->
        val ruleMap = rules.filter { it.type == RoutingRule.TYPE_PROCESS }
            .associateBy({ it.value }, { it.action })
        apps.map { app ->
            app.copy(currentAction = ruleMap[app.packageName])
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Event Indicators (for snackbars & VPN permission dialog)
    private val _uiEvent = MutableSharedFlow<UiEvent>()
    val uiEvent: SharedFlow<UiEvent> = _uiEvent.asSharedFlow()

    sealed interface UiEvent {
        data class ShowSnackbar(val message: String) : UiEvent
        object RequestVpnPermission : UiEvent
    }

    private var restartDebounceJob: Job? = null
    private var pingJob: Job? = null
    private var ipCheckJob: Job? = null
    private var pingAllJob: Job? = null

    init {
        VpnLogger.log("Клиент vlessok инициализирован.")
        loadInstalledApps()

        // Forward service errors to UI snackbar
        viewModelScope.launch {
            VlessVpnService.lastError.collect { err ->
                if (!err.isNullOrBlank()) {
                    _uiEvent.emit(UiEvent.ShowSnackbar(err))
                    VlessVpnService.clearLastError()
                }
            }
        }

        // Automatically measure latency when VPN connects or active profile changes
        viewModelScope.launch {
            combine(vpnState, selectedProfile) { state, profile -> state to profile }
                .distinctUntilChanged()
                .collect { (state, profile) ->
                    if (profile == null) {
                        _latencyMs.value = null
                        _exitIpInfo.value = null
                    } else if (state == VlessVpnService.ConnectionStatus.CONNECTED) {
                        measureLatency()
                        checkExitIp(delayBeforeMs = 800L)
                    } else if (state == VlessVpnService.ConnectionStatus.DISCONNECTED) {
                        _exitIpInfo.value = null
                        measureLatency()
                    }
                }
        }
    }

    fun measureLatency() {
        val target = activeProfile.value ?: selectedProfile.value ?: return
        pingJob?.cancel()
        pingJob = viewModelScope.launch {
            _isPinging.value = true
            val isConnected = vpnState.value == VlessVpnService.ConnectionStatus.CONNECTED
            val result = LatencyChecker.measureLatency(
                serverHost = target.server,
                serverPort = target.port,
                isVpnConnected = isConnected
            )
            _latencyMs.value = result
            _isPinging.value = false
        }
    }

    fun checkExitIp(delayBeforeMs: Long = 0L, userInitiated: Boolean = false) {
        if (vpnState.value != VlessVpnService.ConnectionStatus.CONNECTED) {
            _exitIpInfo.value = null
            if (userInitiated) {
                viewModelScope.launch {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Сначала подключите VPN, чтобы проверить внешний IP."))
                }
            }
            return
        }
        ipCheckJob?.cancel()
        ipCheckJob = viewModelScope.launch {
            if (delayBeforeMs > 0L) delay(delayBeforeMs)
            if (vpnState.value != VlessVpnService.ConnectionStatus.CONNECTED) return@launch
            _isCheckingIp.value = true
            val info = LatencyChecker.fetchExitIp()
            _exitIpInfo.value = info
            _isCheckingIp.value = false
            if (info != null) {
                val cc = if (info.countryCode.isNotEmpty()) " (${info.countryCode})" else ""
                VpnLogger.log("Внешний IP: ${info.ip}$cc")
                if (userInitiated) {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Внешний IP: ${info.ip}$cc"))
                }
            } else {
                VpnLogger.log("Предупреждение: не удалось определить внешний IP через туннель.")
                if (userInitiated) {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Не удалось определить внешний IP (проверьте соединение)."))
                }
            }
        }
    }

    fun pingAllProfiles() {
        val profiles = allProfiles.value
        if (profiles.isEmpty()) return
        pingAllJob?.cancel()
        pingAllJob = viewModelScope.launch {
            _isPingingAll.value = true
            val results = coroutineScope {
                profiles.map { prof ->
                    async(Dispatchers.IO) {
                        prof.id to LatencyChecker.measureDirectTcp(prof.server, prof.port, timeoutMs = 2500)
                    }
                }.awaitAll().toMap()
            }
            _profileLatencies.value = results
            _isPingingAll.value = false
            val aliveCount = results.values.count { it != null }
            _uiEvent.emit(UiEvent.ShowSnackbar("Проверено серверов: $aliveCount из ${profiles.size} отвечают"))
        }
    }

    fun toggleDnsLeak(enabled: Boolean) {
        viewModelScope.launch {
            if (dnsLeakEnabled.value == enabled) return@launch
            preferencesRepository.setDnsLeakProtection(enabled)
            VpnLogger.log("Защита от утечки DNS: ${if (enabled) "включена" else "отключена"}")
            restartVpnIfActive(immediate = true, reason = "обновление настроек DNS")
        }
    }

    fun toggleBlockIpv6(enabled: Boolean) {
        viewModelScope.launch {
            if (blockIpv6Enabled.value == enabled) return@launch
            preferencesRepository.setBlockIpv6(enabled)
            VpnLogger.log("Защита от утечки IPv6: ${if (enabled) "включена" else "отключена"}")
            restartVpnIfActive(immediate = true, reason = "обновление защиты IPv6")
        }
    }

    fun setRoutingMode(mode: String) {
        viewModelScope.launch {
            val normalized = if (mode.equals("GLOBAL", ignoreCase = true)) "GLOBAL" else "RULE"
            if (routingMode.value == normalized) return@launch
            preferencesRepository.setRoutingMode(normalized)
            val label = if (normalized == "GLOBAL") "Глобальный (GLOBAL)" else "По правилам (RULE)"
            VpnLogger.log("Режим маршрутизации изменён: $label")
            restartVpnIfActive(immediate = true, reason = "смена режима на $normalized")
        }
    }

    fun addProfileFromUrl(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            viewModelScope.launch {
                _uiEvent.emit(UiEvent.ShowSnackbar("Вставьте ссылку vless:// или URL подписки."))
            }
            return
        }

        viewModelScope.launch {
            _isImporting.value = true
            try {
                val parsedProfiles: List<VlessProfile>
                val skippedCount: Int

                if (SubscriptionFetcher.isSubscriptionUrl(trimmed)) {
                    VpnLogger.log("Загрузка подписки...")
                    when (val fetchRes = SubscriptionFetcher.fetch(trimmed)) {
                        is SubscriptionFetcher.FetchResult.Error -> {
                            _uiEvent.emit(UiEvent.ShowSnackbar(fetchRes.message))
                            VpnLogger.log("Ошибка подписки: ${fetchRes.message}")
                            return@launch
                        }
                        is SubscriptionFetcher.FetchResult.Success -> {
                            parsedProfiles = fetchRes.profiles
                            skippedCount = fetchRes.errorCount
                        }
                    }
                } else {
                    val batch = VlessUrlParser.parseMultiple(trimmed)
                    if (batch.profiles.isEmpty()) {
                        val msg = batch.firstError ?: "Не удалось распознать ссылку VLESS."
                        _uiEvent.emit(UiEvent.ShowSnackbar(msg))
                        VpnLogger.log("Ошибка импорта VLESS: $msg")
                        return@launch
                    }
                    parsedProfiles = batch.profiles
                    skippedCount = batch.errorCount
                }

                var insertedCount = 0
                var firstInsertedId = -1L
                for (profile in parsedProfiles) {
                    val id = profileRepository.insert(profile)
                    if (id > 0) {
                        if (firstInsertedId <= 0L) firstInsertedId = id
                        insertedCount++
                    }
                }

                if (insertedCount > 0) {
                    if (selectedProfile.value == null && firstInsertedId > 0L) {
                        profileRepository.selectProfile(firstInsertedId)
                    }
                    val summary = when {
                        insertedCount == 1 && skippedCount == 0 ->
                            "Профиль «${parsedProfiles.first().name}» добавлен"
                        skippedCount > 0 ->
                            "Добавлено профилей: $insertedCount (пропущено с ошибками: $skippedCount)"
                        else ->
                            "Добавлено профилей: $insertedCount"
                    }
                    _uiEvent.emit(UiEvent.ShowSnackbar(summary))
                    VpnLogger.log("Импорт завершён: добавлено $insertedCount проф.")
                } else {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Не удалось сохранить профили в базу данных."))
                }
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun updateProfile(
        original: VlessProfile,
        name: String,
        server: String,
        port: Int,
        sni: String,
        path: String,
        xhttpMode: String,
        fp: String,
        sid: String
    ) {
        val cleanName = name.trim().ifEmpty { "${server.trim()}:$port" }
        val cleanServer = server.trim()
        if (cleanServer.isEmpty() || port !in 1..65535) {
            viewModelScope.launch {
                _uiEvent.emit(UiEvent.ShowSnackbar("Укажите корректный адрес сервера и порт (1–65535)."))
            }
            return
        }

        viewModelScope.launch {
            val updated = original.copy(
                name = cleanName,
                server = cleanServer,
                port = port,
                sni = sni.trim(),
                path = path.trim(),
                xhttpMode = xhttpMode.trim().ifEmpty { "auto" },
                fp = fp.trim().ifEmpty { "chrome" },
                sid = sid.trim()
            )
            profileRepository.update(updated)
            _profileLatencies.update { it - original.id }
            _uiEvent.emit(UiEvent.ShowSnackbar("Профиль «$cleanName» обновлён"))
            VpnLogger.log("Обновлён профиль: $cleanName ($cleanServer:$port)")
            if (activeProfile.value?.id == original.id || selectedProfile.value?.id == original.id) {
                restartVpnIfActive(immediate = true, reason = "изменение параметров профиля")
            }
        }
    }

    fun deleteProfile(profile: VlessProfile) {
        viewModelScope.launch {
            val wasSelected = profile.isSelected
            val wasActive = activeProfile.value?.id == profile.id
            profileRepository.delete(profile)
            _uiEvent.emit(UiEvent.ShowSnackbar("Профиль «${profile.name}» удалён."))
            VpnLogger.log("Удалён профиль: ${profile.name}")

            if (wasSelected) {
                val remaining = allProfiles.value.filter { it.id != profile.id }
                val firstProfile = remaining.firstOrNull()
                if (firstProfile != null) {
                    profileRepository.selectProfile(firstProfile.id)
                    if (wasActive) {
                        restartVpnIfActive(immediate = true, reason = "переключение профиля")
                    }
                } else if (wasActive) {
                    stopVpnService()
                }
            }
        }
    }

    fun selectProfile(id: Long) {
        viewModelScope.launch {
            val currentId = selectedProfile.value?.id
            profileRepository.selectProfile(id)
            val prof = profileRepository.getProfileById(id)
            prof?.let {
                VpnLogger.log("Выбран профиль: ${it.name}")
            }
            if (currentId != id) {
                restartVpnIfActive(immediate = true, reason = "смена активного сервера")
            }
        }
    }

    fun addRoutingRule(type: String, value: String, action: String) {
        viewModelScope.launch {
            val result = routingRepository.insertRuleWithNormalization(type, value, action)
            when (result) {
                null -> {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Введите корректное значение правила."))
                    VpnLogger.log("Правило отклонено (пустое значение): TYPE=$type")
                }
                RoutingRuleDao.UpsertResult.INSERTED -> {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Правило добавлено."))
                    VpnLogger.log("Правило добавлено: $type = ${value.trim()} -> $action")
                    if (routingMode.value == "RULE") {
                        restartVpnIfActive(immediate = false, reason = "обновление правил")
                    }
                }
                RoutingRuleDao.UpsertResult.UPDATED -> {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Действие правила обновлено на $action."))
                    VpnLogger.log("Правило обновлено: $type = ${value.trim()} -> $action")
                    if (routingMode.value == "RULE") {
                        restartVpnIfActive(immediate = false, reason = "обновление правил")
                    }
                }
                RoutingRuleDao.UpsertResult.UNCHANGED -> {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Такое правило уже существует."))
                }
            }
        }
    }

    val activePresets: StateFlow<Set<RulePreset>> = routingRules.map { rules ->
        RulePreset.entries.filter { RulePresetEngine.isActive(it, rules) }.toSet()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    fun toggleRulePreset(preset: RulePreset) {
        viewModelScope.launch {
            val currentRules = routingRepository.getAllRules()
            val isCurrentlyActive = RulePresetEngine.isActive(preset, currentRules)

            if (isCurrentlyActive) {
                val toDelete = currentRules.filter { RulePresetEngine.matchesPresetRule(preset, it) }
                for (rule in toDelete) {
                    routingRepository.deleteRule(rule)
                }
                _uiEvent.emit(UiEvent.ShowSnackbar("Пресет «${preset.title}» отключён"))
                VpnLogger.log("Отключён пресет правил: ${preset.title}")
                if (routingMode.value == "RULE") {
                    restartVpnIfActive(immediate = false, reason = "отключение пресета")
                }
            } else {
                val installedSet = _rawInstalledApps.value.map { it.packageName }.toSet()
                val specs = RulePresetEngine.resolveRules(preset, installedSet)
                for (spec in specs) {
                    routingRepository.insertRuleWithNormalization(spec.type, spec.value, spec.action)
                }
                _uiEvent.emit(UiEvent.ShowSnackbar("Пресет «${preset.title}» включён"))
                VpnLogger.log("Включён пресет правил: ${preset.title} (${specs.size} прав.)")
                if (routingMode.value == "RULE") {
                    restartVpnIfActive(immediate = false, reason = "включение пресета")
                }
            }
        }
    }

    fun deleteRoutingRule(rule: RoutingRule) {
        viewModelScope.launch {
            routingRepository.deleteRule(rule)
            _uiEvent.emit(UiEvent.ShowSnackbar("Правило удалено."))
            VpnLogger.log("Правило удалено: ${rule.type} = ${rule.value}")
            if (routingMode.value == "RULE") {
                restartVpnIfActive(immediate = false, reason = "удаление правила")
            }
        }
    }

    fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            if (_isLoadingApps.value) return@launch
            _isLoadingApps.value = true
            try {
                val app = getApplication<Application>()
                val pm = app.packageManager
                val myPackage = app.packageName

                val intent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val resolveList = pm.queryIntentActivities(intent, 0)
                val appMap = mutableMapOf<String, InstalledApp>()

                for (info in resolveList) {
                    val pkg = info.activityInfo.packageName
                    if (pkg == myPackage) continue
                    if (!appMap.containsKey(pkg)) {
                        val name = info.loadLabel(pm).toString()
                        val icon = try { info.loadIcon(pm) } catch (_: Exception) { null }
                        val isSystem = (info.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        appMap[pkg] = InstalledApp(
                            packageName = pkg,
                            name = name,
                            icon = icon,
                            isSystemApp = isSystem
                        )
                    }
                }

                // Also include any packages that are already in routing rules
                val existingRules = routingRules.value.filter { it.type == RoutingRule.TYPE_PROCESS }
                for (rule in existingRules) {
                    if (!appMap.containsKey(rule.value)) {
                        try {
                            val appInfo = pm.getApplicationInfo(rule.value, 0)
                            val name = pm.getApplicationLabel(appInfo).toString()
                            val icon = try { pm.getApplicationIcon(appInfo) } catch (_: Exception) { null }
                            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                            appMap[rule.value] = InstalledApp(
                                packageName = rule.value,
                                name = name,
                                icon = icon,
                                isSystemApp = isSystem
                            )
                        } catch (_: Exception) {
                            appMap[rule.value] = InstalledApp(
                                packageName = rule.value,
                                name = rule.value,
                                icon = null,
                                isSystemApp = false
                            )
                        }
                    }
                }

                _rawInstalledApps.value = appMap.values.sortedBy { it.name.lowercase() }
            } catch (e: Exception) {
                VpnLogger.log("Ошибка загрузки списка приложений: ${e.message}")
            } finally {
                _isLoadingApps.value = false
            }
        }
    }

    fun setAppRule(packageName: String, action: String) {
        viewModelScope.launch {
            val result = routingRepository.upsertAppRule(packageName, action)
            if (result != RoutingRuleDao.UpsertResult.UNCHANGED) {
                val actionLabel = if (action == RoutingRule.ACTION_PROXY) "VPN" else "Обход"
                _uiEvent.emit(UiEvent.ShowSnackbar("$packageName → $actionLabel"))
                VpnLogger.log("Правило приложения: $packageName -> $action")
                if (routingMode.value == "RULE") {
                    restartVpnIfActive(immediate = false, reason = "изменение правил приложений")
                }
            }
        }
    }

    fun removeAppRule(packageName: String) {
        viewModelScope.launch {
            val existing = routingRules.value.find { it.type == RoutingRule.TYPE_PROCESS && it.value == packageName }
            if (existing != null) {
                routingRepository.deleteRule(existing)
                _uiEvent.emit(UiEvent.ShowSnackbar("Правило для $packageName удалено"))
                VpnLogger.log("Удалено правило приложения: $packageName")
                if (routingMode.value == "RULE") {
                    restartVpnIfActive(immediate = false, reason = "удаление правила приложения")
                }
            }
        }
    }

    fun setBatchAppRules(packageNames: List<String>, action: String) {
        if (packageNames.isEmpty()) return
        viewModelScope.launch {
            for (pkg in packageNames) {
                routingRepository.upsertAppRule(pkg, action)
            }
            val actionLabel = if (action == RoutingRule.ACTION_PROXY) "VPN" else "Обход"
            _uiEvent.emit(UiEvent.ShowSnackbar("Настроено приложений (${packageNames.size}) → $actionLabel"))
            VpnLogger.log("Пакетное правило (${packageNames.size} прил.) -> $action")
            if (routingMode.value == "RULE") {
                restartVpnIfActive(immediate = false, reason = "пакетное обновление правил")
            }
        }
    }

    fun clearLogs() {
        VpnLogger.clear()
        VpnLogger.log("Журнал событий очищен.")
    }

    fun toggleVpnConnection(context: Context) {
        val currentStatus = vpnState.value
        if (currentStatus == VlessVpnService.ConnectionStatus.CONNECTED ||
            currentStatus == VlessVpnService.ConnectionStatus.CONNECTING
        ) {
            stopVpnService(context)
        } else if (currentStatus == VlessVpnService.ConnectionStatus.DISCONNECTED) {
            val active = selectedProfile.value
            if (active == null) {
                viewModelScope.launch {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Сначала импортируйте и выберите VLESS-профиль!"))
                }
                return
            }

            val prepareIntent = VpnService.prepare(context)
            if (prepareIntent != null) {
                viewModelScope.launch {
                    _uiEvent.emit(UiEvent.RequestVpnPermission)
                }
            } else {
                startVpnServiceDirectly(context, active.id)
            }
        }
    }

    fun startVpnServiceDirectly(context: Context, profileId: Long) {
        sendServiceAction(context, VlessVpnService.ACTION_START, profileId)
    }

    private fun stopVpnService(context: Context = getApplication()) {
        restartDebounceJob?.cancel()
        val intent = Intent(context, VlessVpnService::class.java).apply {
            action = VlessVpnService.ACTION_STOP
        }
        context.startService(intent)
    }

    private fun restartVpnIfActive(immediate: Boolean, reason: String) {
        val state = vpnState.value
        if (state != VlessVpnService.ConnectionStatus.CONNECTED &&
            state != VlessVpnService.ConnectionStatus.CONNECTING
        ) {
            return
        }
        val profile = selectedProfile.value ?: activeProfile.value ?: return
        restartDebounceJob?.cancel()
        restartDebounceJob = viewModelScope.launch {
            if (!immediate) {
                delay(550)
            }
            val currentState = vpnState.value
            if (currentState == VlessVpnService.ConnectionStatus.CONNECTED ||
                currentState == VlessVpnService.ConnectionStatus.CONNECTING
            ) {
                _uiEvent.emit(UiEvent.ShowSnackbar("Перезапуск туннеля ($reason)..."))
                sendServiceAction(getApplication(), VlessVpnService.ACTION_RESTART, profile.id)
            }
        }
    }

    private fun sendServiceAction(context: Context, action: String, profileId: Long) {
        val currentSettings = settings.value
        val intent = Intent(context, VlessVpnService::class.java).apply {
            this.action = action
            putExtra(VlessVpnService.EXTRA_PROFILE_ID, profileId)
            putExtra(VlessVpnService.EXTRA_ROUTING_MODE, currentSettings.routingMode)
            putExtra(VlessVpnService.EXTRA_DNS_LEAK, currentSettings.dnsLeakProtection)
            putExtra(VlessVpnService.EXTRA_BLOCK_IPV6, currentSettings.blockIpv6)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    class Factory(
        private val application: Application,
        private val profileRepository: VlessProfileRepository,
        private val routingRepository: RoutingRuleRepository,
        private val preferencesRepository: VlessPreferencesRepository
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(VpnViewModel::class.java)) {
                @Suppress("UNCHECKED_CAST")
                return VpnViewModel(
                    application = application,
                    profileRepository = profileRepository,
                    routingRepository = routingRepository,
                    preferencesRepository = preferencesRepository
                ) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }
}
