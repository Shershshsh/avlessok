package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.*
import com.example.log.DiagnosticReportBuilder
import com.example.log.VpnLogger
import com.example.network.LatencyChecker
import com.example.network.MtuDetector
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class VpnViewModel(
    application: Application,
    private val profileRepository: VlessProfileRepository,
    private val routingRepository: RoutingRuleRepository,
    private val preferencesRepository: VlessPreferencesRepository,
    private val subscriptionRepository: SubscriptionRepository? = null
) : AndroidViewModel(application) {

    companion object {
        private const val LOCAL_PROBE_SOCKS_PORT = 20809
    }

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
    val activeMtu: StateFlow<Int> = VlessVpnService.activeMtu
    val activeMtuSummary: StateFlow<String> = VlessVpnService.activeMtuSummary
    val tunnelHealthWarning: StateFlow<com.example.vpn.TunnelHealthWarning?> = VlessVpnService.tunnelHealthWarning

    // Database Reactive Streams
    val allProfiles: StateFlow<List<VlessProfile>> = profileRepository.allProfiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedProfile: StateFlow<VlessProfile?> = profileRepository.selectedProfile
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val allSubscriptions: StateFlow<List<Subscription>> = (subscriptionRepository?.allSubscriptions ?: flowOf(emptyList()))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _refreshingSubscriptionIds = MutableStateFlow<Set<Long>>(emptySet())
    val refreshingSubscriptionIds: StateFlow<Set<Long>> = _refreshingSubscriptionIds.asStateFlow()

    private val _pendingDeepLinkUri = MutableStateFlow<String?>(null)
    val pendingDeepLinkUri: StateFlow<String?> = _pendingDeepLinkUri.asStateFlow()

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

    val autoConnectOnBootEnabled: StateFlow<Boolean> = settings.map { it.autoConnectOnBoot }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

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

    private val _importError = MutableStateFlow<String?>(null)
    val importError: StateFlow<String?> = _importError.asStateFlow()

    fun clearImportError() {
        _importError.value = null
    }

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

    val activePresets: StateFlow<Set<RulePreset>> = routingRules.map { rules ->
        RulePreset.entries.filter { RulePresetEngine.isActive(it, rules) }.toSet()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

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
        VpnLogger.init(application.applicationContext)
        VpnLogger.logAction("Старт", "Открыт клиент vlessok")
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

        // Automatically measure latency & Exit IP when VPN connects or selected profile changes
        viewModelScope.launch {
            combine(vpnState, selectedProfile) { state, profile -> state to profile }
                .distinctUntilChanged()
                .collect { (state, profile) ->
                    if (profile == null) {
                        _latencyMs.value = null
                        _exitIpInfo.value = null
                    } else if (state == VlessVpnService.ConnectionStatus.CONNECTED) {
                        measureLatency(delayBeforeMs = 450L, retryOnFailure = true)
                        checkExitIp(delayBeforeMs = 900L)
                    } else if (state == VlessVpnService.ConnectionStatus.DISCONNECTED) {
                        _exitIpInfo.value = null
                        measureLatency()
                    }
                }
        }
    }

    fun measureLatency(delayBeforeMs: Long = 0L, retryOnFailure: Boolean = false) {
        val target = activeProfile.value ?: selectedProfile.value ?: return
        pingJob?.cancel()
        pingJob = viewModelScope.launch {
            _isPinging.value = true
            if (delayBeforeMs > 0L) delay(delayBeforeMs)
            val isConnected = vpnState.value == VlessVpnService.ConnectionStatus.CONNECTED
            var result = LatencyChecker.measureLatency(
                serverHost = target.server,
                serverPort = target.port,
                isVpnConnected = isConnected,
                isUdpProtocol = target.isHysteria2
            )
            if (result == null && retryOnFailure && isConnected && vpnState.value == VlessVpnService.ConnectionStatus.CONNECTED) {
                delay(800L)
                if (vpnState.value == VlessVpnService.ConnectionStatus.CONNECTED) {
                    result = LatencyChecker.measureLatency(
                        serverHost = target.server,
                        serverPort = target.port,
                        isVpnConnected = true,
                        isUdpProtocol = target.isHysteria2
                    )
                }
            }
            _latencyMs.value = result
            _isPinging.value = false
            if (isConnected) {
                if (result != null) {
                    VlessVpnService.clearTunnelHealthWarning()
                    VpnLogger.log("Пинг через туннель: $result мс")
                } else {
                    VpnLogger.log("Предупреждение: тестовый запрос через прокси не прошёл — трафик через сервер не отвечает.")
                    if (VlessVpnService.tunnelHealthWarning.value == null) {
                        VlessVpnService.reportTunnelHealthWarning(
                            com.example.vpn.TunnelHealthWarning(
                                code = com.example.vpn.TunnelWarningCode.SERVER_UNREACHABLE,
                                title = "Туннель не пропускает трафик",
                                message = "Проверка пинга через VPN не получила ответа. Откройте «Журнал» или переподключитесь."
                            )
                        )
                    }
                }
            }
        }
    }

    fun reconnectVpn() {
        VpnLogger.logAction("VPN", "Нажато переподключение")
        VlessVpnService.clearTunnelHealthWarning()
        restartVpnIfActive(immediate = true, reason = "повторное подключение")
    }

    fun checkExitIp(delayBeforeMs: Long = 0L, userInitiated: Boolean = false) {
        if (userInitiated) {
            VpnLogger.logAction("Диагностика", "Запрошена проверка внешнего IP")
        }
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
                VlessVpnService.clearTunnelHealthWarning()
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
        VpnLogger.logAction("Профили", "Запущена проверка пинга всех серверов (${profiles.size})")
        pingAllJob?.cancel()
        pingAllJob = viewModelScope.launch {
            _isPingingAll.value = true
            val semaphore = Semaphore(4)
            val results = coroutineScope {
                profiles.map { prof ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            prof.id to LatencyChecker.measureDirectTcp(
                                host = prof.server,
                                port = prof.port,
                                timeoutMs = 2500,
                                isUdpProtocol = prof.isHysteria2
                            )
                        }
                    }
                }.awaitAll().toMap()
            }
            _profileLatencies.value = results
            _isPingingAll.value = false
            val aliveCount = results.values.count { it != null }
            val hasHy2 = profiles.any { it.isHysteria2 }
            val note = if (hasHy2) " (для Hysteria 2 точный пинг измеряется после подключения)" else ""
            VpnLogger.log("Проверка пинга завершена: $aliveCount из ${profiles.size} отвечают")
            _uiEvent.emit(UiEvent.ShowSnackbar("Проверено серверов: $aliveCount из ${profiles.size} отвечают$note"))
        }
    }

    fun selectFastestProfile() {
        val profiles = allProfiles.value
        val latencies = _profileLatencies.value
        val best = profiles
            .mapNotNull { prof -> latencies[prof.id]?.let { ms -> prof to ms } }
            .minByOrNull { it.second }

        if (best == null) {
            viewModelScope.launch {
                _uiEvent.emit(UiEvent.ShowSnackbar("Сначала нажмите «Пинг всех», чтобы найти самый быстрый сервер."))
            }
            return
        }
        val (fastestProfile, fastestMs) = best
        VpnLogger.logAction("Профили", "Выбран самый быстрый сервер: ${fastestProfile.name} ($fastestMs мс)")
        selectProfile(fastestProfile.id)
        viewModelScope.launch {
            _uiEvent.emit(UiEvent.ShowSnackbar("Выбран быстрый сервер: ${fastestProfile.name} ($fastestMs мс)"))
        }
    }

    fun toggleDnsLeak(enabled: Boolean) {
        viewModelScope.launch {
            if (dnsLeakEnabled.value == enabled) return@launch
            preferencesRepository.setDnsLeakProtection(enabled)
            VpnLogger.logAction("Настройки", "Защита от утечки DNS: ${if (enabled) "вкл" else "выкл"}")
            restartVpnIfActive(immediate = true, reason = "обновление настроек DNS")
        }
    }

    fun toggleBlockIpv6(enabled: Boolean) {
        viewModelScope.launch {
            if (blockIpv6Enabled.value == enabled) return@launch
            preferencesRepository.setBlockIpv6(enabled)
            VpnLogger.logAction("Настройки", "Блокировка IPv6: ${if (enabled) "вкл" else "выкл"}")
            restartVpnIfActive(immediate = true, reason = "обновление защиты IPv6")
        }
    }

    fun setRoutingMode(mode: String) {
        viewModelScope.launch {
            val normalized = if (mode.equals("GLOBAL", ignoreCase = true)) "GLOBAL" else "RULE"
            if (routingMode.value == normalized) return@launch
            preferencesRepository.setRoutingMode(normalized)
            val label = if (normalized == "GLOBAL") "Весь трафик (GLOBAL)" else "По правилам (RULE)"
            VpnLogger.logAction("Режим", "Переключён режим: $label")
            restartVpnIfActive(immediate = true, reason = "смена режима на $normalized")
        }
    }

    fun toggleAutoConnectOnBoot(enabled: Boolean) {
        viewModelScope.launch {
            if (autoConnectOnBootEnabled.value == enabled) return@launch
            preferencesRepository.setAutoConnectOnBoot(enabled)
            VpnLogger.logAction("Настройки", "Автозапуск после перезагрузки: ${if (enabled) "вкл" else "выкл"}")
        }
    }

    fun resetSettings() {
        viewModelScope.launch {
            preferencesRepository.resetToDefaults()
            VpnLogger.logAction("Настройки", "Настройки сброшены к значениям по умолчанию")
            _uiEvent.emit(UiEvent.ShowSnackbar("Настройки сброшены к значениям по умолчанию."))
            restartVpnIfActive(immediate = true, reason = "сброс настроек")
        }
    }

    fun handleIncomingDeepLink(uriString: String?) {
        val clean = uriString?.trim().orEmpty()
        if (clean.isEmpty()) return
        if (VlessUrlParser.isSupportedProfileUri(clean)) {
            VpnLogger.logAction("Импорт", "Получена внешняя ссылка конфигурации")
            _pendingDeepLinkUri.value = clean
        } else {
            viewModelScope.launch {
                _uiEvent.emit(UiEvent.ShowSnackbar("Неподдерживаемая ссылка: ожидается vless://, hysteria2:// или hy2://"))
            }
        }
    }

    fun dismissPendingDeepLink() {
        _pendingDeepLinkUri.value = null
    }

    fun confirmImportPendingDeepLink() {
        val uri = _pendingDeepLinkUri.value ?: return
        _pendingDeepLinkUri.value = null
        addProfileFromUrl(uri)
    }

    fun addProfileFromUrl(rawInput: String, customSubName: String = "", onSuccess: () -> Unit = {}) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            _importError.value = "Вставьте ссылку vless://, hysteria2:// или URL подписки."
            return
        }

        viewModelScope.launch {
            _isImporting.value = true
            _importError.value = null
            try {
                if (SubscriptionFetcher.isSubscriptionUrl(trimmed)) {
                    VpnLogger.logAction("Подписки", "Загрузка подписки (${SubscriptionFetcher.defaultSubscriptionName(trimmed)})")
                    val fallbackPort = if (vpnState.value == VlessVpnService.ConnectionStatus.CONNECTED) {
                        LOCAL_PROBE_SOCKS_PORT
                    } else {
                        null
                    }
                    when (val fetchRes = SubscriptionFetcher.fetch(trimmed, fallbackProxyPort = fallbackPort)) {
                        is SubscriptionFetcher.FetchResult.Error -> {
                            _importError.value = fetchRes.message
                            _uiEvent.emit(UiEvent.ShowSnackbar(fetchRes.message))
                            VpnLogger.log("Ошибка подписки: ${fetchRes.message}")
                            return@launch
                        }
                        is SubscriptionFetcher.FetchResult.Success -> {
                            val subRepo = subscriptionRepository
                            if (subRepo != null) {
                                val resolvedName = customSubName.trim()
                                    .ifEmpty { fetchRes.metadata.title?.trim().orEmpty() }
                                    .ifEmpty { SubscriptionFetcher.defaultSubscriptionName(trimmed) }
                                val subId = subRepo.upsert(
                                    Subscription(
                                        name = resolvedName,
                                        url = trimmed,
                                        lastUpdatedMs = System.currentTimeMillis(),
                                        uploadBytes = fetchRes.metadata.uploadBytes,
                                        downloadBytes = fetchRes.metadata.downloadBytes,
                                        totalBytes = fetchRes.metadata.totalBytes,
                                        expireEpochSec = fetchRes.metadata.expireEpochSec,
                                        profileCount = fetchRes.profiles.size
                                    )
                                )
                                profileRepository.replaceSubscriptionProfiles(subId, fetchRes.profiles)
                                val summary = if (fetchRes.errorCount > 0) {
                                    "Подписка «$resolvedName»: ${fetchRes.profiles.size} узлов (пропущено: ${fetchRes.errorCount})"
                                } else {
                                    "Подписка «$resolvedName» сохранена (${fetchRes.profiles.size} узлов)"
                                }
                                _uiEvent.emit(UiEvent.ShowSnackbar(summary))
                                VpnLogger.logAction("Подписки", "Сохранена «$resolvedName» (${fetchRes.profiles.size} узлов)")
                                onSuccess()
                                return@launch
                            } else {
                                insertManualProfiles(fetchRes.profiles, fetchRes.errorCount, onSuccess)
                                return@launch
                            }
                        }
                    }
                } else {
                    val batch = VlessUrlParser.parseMultiple(trimmed)
                    if (batch.profiles.isEmpty()) {
                        val msg = batch.firstError ?: "Не удалось распознать ссылку VLESS или Hysteria 2."
                        _importError.value = msg
                        _uiEvent.emit(UiEvent.ShowSnackbar(msg))
                        VpnLogger.log("Ошибка импорта профиля: $msg")
                        return@launch
                    }
                    insertManualProfiles(batch.profiles, batch.errorCount, onSuccess)
                }
            } finally {
                _isImporting.value = false
            }
        }
    }

    private suspend fun insertManualProfiles(
        parsedProfiles: List<VlessProfile>,
        skippedCount: Int,
        onSuccess: () -> Unit
    ) {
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
            VpnLogger.logAction("Профили", "Импортировано профилей: $insertedCount (пропущено: $skippedCount)")
            onSuccess()
        } else {
            val err = "Не удалось сохранить профили в базу данных."
            _importError.value = err
            _uiEvent.emit(UiEvent.ShowSnackbar(err))
        }
    }

    fun refreshSubscription(subscription: Subscription) {
        val subRepo = subscriptionRepository ?: return
        if (subscription.id in _refreshingSubscriptionIds.value) return
        viewModelScope.launch {
            _refreshingSubscriptionIds.update { it + subscription.id }
            VpnLogger.logAction("Подписки", "Обновление подписки «${subscription.name}»")
            try {
                val fallbackPort = if (vpnState.value == VlessVpnService.ConnectionStatus.CONNECTED) {
                    LOCAL_PROBE_SOCKS_PORT
                } else {
                    null
                }
                when (val res = SubscriptionFetcher.fetch(subscription.url, fallbackProxyPort = fallbackPort)) {
                    is SubscriptionFetcher.FetchResult.Error -> {
                        _uiEvent.emit(UiEvent.ShowSnackbar("«${subscription.name}»: ${res.message}"))
                        VpnLogger.log("Ошибка обновления подписки «${subscription.name}»: ${res.message}")
                    }
                    is SubscriptionFetcher.FetchResult.Success -> {
                        val updatedSub = subscription.copy(
                            name = res.metadata.title?.takeIf { it.isNotBlank() } ?: subscription.name,
                            lastUpdatedMs = System.currentTimeMillis(),
                            uploadBytes = res.metadata.uploadBytes,
                            downloadBytes = res.metadata.downloadBytes,
                            totalBytes = res.metadata.totalBytes,
                            expireEpochSec = res.metadata.expireEpochSec,
                            profileCount = res.profiles.size
                        )
                        subRepo.upsert(updatedSub)
                        val activeBefore = activeProfile.value
                        profileRepository.replaceSubscriptionProfiles(subscription.id, res.profiles)
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar("Подписка «${updatedSub.name}» обновлена (${res.profiles.size} узлов)")
                        )
                        VpnLogger.logAction("Подписки", "Обновлена «${updatedSub.name}»: ${res.profiles.size} узлов")
                        if (activeBefore?.subscriptionId == subscription.id) {
                            restartVpnIfActive(immediate = true, reason = "обновление подписки")
                        }
                    }
                }
            } finally {
                _refreshingSubscriptionIds.update { it - subscription.id }
            }
        }
    }

    fun refreshAllSubscriptions() {
        val subs = allSubscriptions.value
        if (subs.isEmpty()) return
        subs.forEach { refreshSubscription(it) }
    }

    fun deleteSubscription(subscription: Subscription) {
        val subRepo = subscriptionRepository ?: return
        viewModelScope.launch {
            val activeWasFromSub = activeProfile.value?.subscriptionId == subscription.id
            val selectedWasFromSub = selectedProfile.value?.subscriptionId == subscription.id
            profileRepository.deleteBySubscriptionId(subscription.id)
            subRepo.delete(subscription)
            _uiEvent.emit(UiEvent.ShowSnackbar("Подписка «${subscription.name}» и её профили удалены."))
            VpnLogger.logAction("Подписки", "Удалена подписка: ${subscription.name}")

            if (selectedWasFromSub) {
                val next = profileRepository.getAllProfiles().firstOrNull()
                if (next != null) {
                    profileRepository.selectProfile(next.id)
                    if (activeWasFromSub) {
                        restartVpnIfActive(immediate = true, reason = "удаление подписки")
                    }
                } else if (activeWasFromSub) {
                    stopVpnService()
                }
            }
        }
    }

    fun updateProfile(
        original: VlessProfile,
        name: String,
        server: String,
        port: Int,
        uuid: String = original.uuid,
        type: String = original.type,
        security: String = original.security,
        sni: String,
        pbk: String = original.pbk,
        path: String,
        host: String = original.host,
        serviceName: String = original.serviceName,
        xhttpMode: String,
        fp: String,
        sid: String,
        flow: String = original.flow,
        alpn: String = original.alpn,
        allowInsecure: Boolean = original.allowInsecure,
        spiderX: String = original.spiderX,
        extra: String = original.extra,
        protocol: String = original.protocol,
        obfsType: String = original.obfsType,
        obfsPassword: String = original.obfsPassword,
        upMbps: Int = original.upMbps,
        downMbps: Int = original.downMbps,
        mport: String = original.mport,
        encryption: String = original.encryption,
        pqv: String = original.pqv
    ) {
        val cleanProtocol = if (protocol.equals(VlessProfile.PROTOCOL_HYSTERIA2, ignoreCase = true)) {
            VlessProfile.PROTOCOL_HYSTERIA2
        } else {
            VlessProfile.PROTOCOL_VLESS
        }
        val isHy2 = cleanProtocol == VlessProfile.PROTOCOL_HYSTERIA2
        val cleanServer = server.trim()
        val cleanUuid = uuid.trim()
        val cleanSecurity = if (isHy2) "tls" else security.trim().lowercase().ifEmpty { "none" }
        val cleanPbk = pbk.trim()
        val cleanObfsType = obfsType.trim().lowercase()
        val cleanObfsPassword = obfsPassword.trim()
        val cleanMport = mport.trim()
        val cleanName = name.trim().ifEmpty { "$cleanServer:$port" }

        if (cleanServer.isEmpty() || port !in 1..65535) {
            emitValidationError("Укажите корректный адрес сервера и порт (1–65535).")
            return
        }
        if (isHy2) {
            if (cleanUuid.isEmpty()) {
                emitValidationError("Укажите пароль (auth) для Hysteria 2.")
                return
            }
            if (cleanObfsType == "salamander" && cleanObfsPassword.isEmpty()) {
                emitValidationError("Для обфускации Salamander укажите пароль obfs-password.")
                return
            }
            if (!VlessUrlParser.isValidMport(cleanMport)) {
                emitValidationError("Некорректный формат mport (пример: 20000-50000).")
                return
            }
        } else {
            if (!VlessUrlParser.isValidUuid(cleanUuid)) {
                emitValidationError("Укажите корректный UUID профиля.")
                return
            }
            if (cleanSecurity == "reality" && cleanPbk.isEmpty()) {
                emitValidationError("Для Reality необходимо указать публичный ключ (pbk).")
                return
            }
        }

        viewModelScope.launch {
            val updated = VlessProfile.createSecure(
                name = cleanName,
                server = cleanServer,
                port = port,
                uuidStr = cleanUuid,
                type = if (isHy2) "quic" else type.trim().lowercase().ifEmpty { "tcp" },
                security = cleanSecurity,
                sni = sni.trim(),
                pbkStr = cleanPbk,
                sid = sid.trim(),
                fp = fp.trim().ifEmpty { "chrome" },
                path = path.trim(),
                serviceName = serviceName.trim(),
                host = host.trim(),
                isSelected = original.isSelected,
                flow = flow.trim(),
                alpn = alpn.trim(),
                allowInsecure = allowInsecure,
                xhttpMode = xhttpMode.trim().ifEmpty { "auto" },
                spiderX = spiderX.trim().ifEmpty { "/" },
                extra = extra.trim(),
                protocol = cleanProtocol,
                subscriptionId = original.subscriptionId,
                obfsType = cleanObfsType,
                obfsPasswordStr = cleanObfsPassword,
                upMbps = upMbps.coerceIn(0, 10_000),
                downMbps = downMbps.coerceIn(0, 10_000),
                mport = cleanMport,
                encryption = if (isHy2) "none" else encryption.trim().ifEmpty { "none" },
                pqv = if (!isHy2 && cleanSecurity == "reality") pqv.trim() else ""
            ).copy(id = original.id)

            profileRepository.update(updated)
            _profileLatencies.update { it - original.id }
            _uiEvent.emit(UiEvent.ShowSnackbar("Профиль «$cleanName» обновлён"))
            VpnLogger.logAction("Профили", "Обновлён профиль: $cleanName ($cleanServer:$port)")
            if (activeProfile.value?.id == original.id || selectedProfile.value?.id == original.id) {
                restartVpnIfActive(immediate = true, reason = "изменение параметров профиля")
            }
        }
    }

    private fun emitValidationError(message: String) {
        viewModelScope.launch {
            _uiEvent.emit(UiEvent.ShowSnackbar(message))
        }
    }

    fun deleteProfile(profile: VlessProfile) {
        viewModelScope.launch {
            val wasSelected = profile.isSelected
            val wasActive = activeProfile.value?.id == profile.id
            profileRepository.delete(profile)
            _profileLatencies.update { it - profile.id }
            _uiEvent.emit(UiEvent.ShowSnackbar("Профиль «${profile.name}» удалён."))
            VpnLogger.logAction("Профили", "Удалён профиль: ${profile.name}")

            if (wasSelected) {
                val remaining = profileRepository.getAllProfiles().filter { it.id != profile.id }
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
                VpnLogger.logAction("Профили", "Выбран сервер: ${it.name}")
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
                    VpnLogger.logAction("Правила", "Добавлено: $type = ${value.trim()} -> $action")
                    if (routingMode.value == "RULE") {
                        restartVpnIfActive(immediate = false, reason = "обновление правил")
                    }
                }
                RoutingRuleDao.UpsertResult.UPDATED -> {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Действие правила обновлено на $action."))
                    VpnLogger.logAction("Правила", "Обновлено: $type = ${value.trim()} -> $action")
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
                VpnLogger.logAction("Правила", "Отключён пресет: ${preset.title}")
                if (routingMode.value == "RULE") {
                    restartVpnIfActive(immediate = false, reason = "отключение пресета")
                }
            } else {
                val installedSet = InstalledAppsLoader.resolveInstalledPackageSet(
                    context = getApplication(),
                    cachedApps = _rawInstalledApps.value,
                    candidatePackages = preset.candidatePackages
                )
                val specs = RulePresetEngine.resolveRules(preset, installedSet)
                for (spec in specs) {
                    routingRepository.insertRuleWithNormalization(spec.type, spec.value, spec.action)
                }
                _uiEvent.emit(UiEvent.ShowSnackbar("Пресет «${preset.title}» включён"))
                VpnLogger.logAction("Правила", "Включён пресет: ${preset.title} (${specs.size} прав.)")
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
            VpnLogger.logAction("Правила", "Удалено: ${rule.type} = ${rule.value}")
            if (routingMode.value == "RULE") {
                restartVpnIfActive(immediate = false, reason = "удаление правила")
            }
        }
    }

    fun clearAppRules() {
        viewModelScope.launch {
            val appRules = routingRules.value.filter { it.type == RoutingRule.TYPE_PROCESS }
            if (appRules.isEmpty()) return@launch
            for (rule in appRules) {
                routingRepository.deleteRule(rule)
            }
            _uiEvent.emit(UiEvent.ShowSnackbar("Выбор приложений сброшен — работают правила по доменам."))
            VpnLogger.logAction("Правила", "Сброшены правила приложений (${appRules.size} шт.)")
            if (routingMode.value == "RULE") {
                restartVpnIfActive(immediate = false, reason = "сброс списка приложений")
            }
        }
    }

    fun clearAllRoutingRules() {
        viewModelScope.launch {
            if (routingRules.value.isEmpty()) return@launch
            routingRepository.clearRules()
            _uiEvent.emit(UiEvent.ShowSnackbar("Все правила маршрутизации удалены."))
            VpnLogger.logAction("Правила", "Очищены все правила маршрутизации")
            if (routingMode.value == "RULE") {
                restartVpnIfActive(immediate = false, reason = "очистка правил")
            }
        }
    }

    fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            if (_isLoadingApps.value) return@launch
            _isLoadingApps.value = true
            try {
                _rawInstalledApps.value = InstalledAppsLoader.load(
                    context = getApplication(),
                    existingProcessRules = routingRules.value
                )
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
                VpnLogger.logAction("Правила", "Приложение $packageName -> $action")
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
                VpnLogger.logAction("Правила", "Удалено правило приложения: $packageName")
                if (routingMode.value == "RULE") {
                    restartVpnIfActive(immediate = false, reason = "удаление правила приложения")
                }
            }
        }
    }

    fun clearLogs() {
        VpnLogger.clear()
        VpnLogger.logAction("Диагностика", "Журнал событий очищен пользователем")
    }

    fun getDiagnosticLogSizeBytes(): Long = VpnLogger.logSizeBytes.value

    private fun buildDiagnosticSnapshot(): DiagnosticReportBuilder.Snapshot {
        return DiagnosticReportBuilder.Snapshot(
            status = vpnState.value,
            activeProfile = activeProfile.value,
            selectedProfile = selectedProfile.value,
            settings = settings.value,
            coreVersion = singBoxVersion.value,
            corePid = singBoxPid.value,
            tunFd = tunFd.value,
            activeMtu = activeMtu.value,
            activeMtuSummary = activeMtuSummary.value,
            latencyMs = latencyMs.value,
            exitIpInfo = exitIpInfo.value,
            healthWarning = tunnelHealthWarning.value,
            routingRules = routingRules.value,
            coreOutputLines = singBoxOutputLog.value,
            lastCoreOutput = singBoxLastOutput.value,
            lastConfig = lastGeneratedConfig.value
        )
    }

    fun buildRedactedDiagnosticsText(): String {
        VpnLogger.logAction("Диагностика", "Скопирован очищенный отчёт диагностики")
        return DiagnosticReportBuilder.buildClipboardText(buildDiagnosticSnapshot(), logs.value)
    }

    fun createShareDiagnosticsIntent(context: Context): Intent? {
        return DiagnosticReportBuilder.createShareIntent(context, buildDiagnosticSnapshot())
    }

    fun toggleVpnConnection(context: Context) {
        val currentStatus = vpnState.value
        if (currentStatus == VlessVpnService.ConnectionStatus.CONNECTED ||
            currentStatus == VlessVpnService.ConnectionStatus.CONNECTING
        ) {
            VpnLogger.logAction("VPN", "Пользователь нажал «Отключить»")
            stopVpnService(context)
        } else if (currentStatus == VlessVpnService.ConnectionStatus.DISCONNECTED) {
            val active = selectedProfile.value
            if (active == null) {
                VpnLogger.logAction("VPN", "Попытка подключения без выбранного профиля")
                viewModelScope.launch {
                    _uiEvent.emit(UiEvent.ShowSnackbar("Сначала добавьте и выберите сервер во вкладке «Профили»!"))
                }
                return
            }

            val prepareIntent = VpnService.prepare(context)
            if (prepareIntent != null) {
                VpnLogger.logAction("VPN", "Запрос системного разрешения VPN")
                viewModelScope.launch {
                    _uiEvent.emit(UiEvent.RequestVpnPermission)
                }
            } else {
                VpnLogger.logAction("VPN", "Пользователь нажал «Подключить» (${active.name})")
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
        try {
            context.startService(intent)
        } catch (e: Exception) {
            VpnLogger.log("Не удалось отправить команду остановки VPN: ${e.message}")
        }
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
            putExtra(VlessVpnService.EXTRA_MTU, MtuDetector.AUTO_MTU)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: Exception) {
            VpnLogger.log("Ошибка запуска VPN-сервиса: ${e.message}")
            viewModelScope.launch {
                _uiEvent.emit(UiEvent.ShowSnackbar("Не удалось запустить VPN-сервис: ${e.message ?: "ошибка системы"}"))
            }
        }
    }

    class Factory(
        private val application: Application,
        private val profileRepository: VlessProfileRepository,
        private val routingRepository: RoutingRuleRepository,
        private val preferencesRepository: VlessPreferencesRepository,
        private val subscriptionRepository: SubscriptionRepository? = null
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(VpnViewModel::class.java)) {
                @Suppress("UNCHECKED_CAST")
                return VpnViewModel(
                    application = application,
                    profileRepository = profileRepository,
                    routingRepository = routingRepository,
                    preferencesRepository = preferencesRepository,
                    subscriptionRepository = subscriptionRepository
                ) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }
}
