package com.example.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.config.SingBoxConfigGenerator
import com.example.config.XrayConfigGenerator
import com.example.data.AppDatabase
import com.example.data.AppDependencyResolver
import com.example.data.RoutingRule
import com.example.data.VlessPreferencesRepository
import com.example.data.VlessProfile
import com.example.log.VpnLogger
import com.example.network.MtuDetector
import com.example.network.TrafficFormatter
import com.example.telemetry.AppTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress

class VlessVpnService : VpnService() {

    enum class ConnectionStatus {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        DISCONNECTING
    }

    internal data class LaunchParams(
        val profileId: Long,
        val routingMode: String,
        val dnsLeak: Boolean,
        val blockIpv6: Boolean,
        val configuredMtu: Int = MtuDetector.AUTO_MTU
    )

    companion object {
        private const val TAG = "VlessVpnService"
        const val ACTION_START = "com.example.vpn.START"
        const val ACTION_STOP = "com.example.vpn.STOP"
        const val ACTION_RESTART = "com.example.vpn.RESTART"

        const val EXTRA_PROFILE_ID = "EXTRA_PROFILE_ID"
        const val EXTRA_ROUTING_MODE = "EXTRA_ROUTING_MODE"
        const val EXTRA_DNS_LEAK = "EXTRA_DNS_LEAK"
        const val EXTRA_BLOCK_IPV6 = "EXTRA_BLOCK_IPV6"
        const val EXTRA_MTU = "EXTRA_MTU"

        private const val LOCAL_PROXY_PORT = 20808
        private const val NETWORK_CHANGE_DEBOUNCE_MS = 1600L

        private val _vpnState = MutableStateFlow(ConnectionStatus.DISCONNECTED)
        val vpnState: StateFlow<ConnectionStatus> = _vpnState.asStateFlow()

        private val _activeProfile = MutableStateFlow<VlessProfile?>(null)
        val activeProfile: StateFlow<VlessProfile?> = _activeProfile.asStateFlow()

        private val _selectedMode = MutableStateFlow("RULE")
        val selectedMode: StateFlow<String> = _selectedMode.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()

        private val _tunnelHealthWarning = MutableStateFlow<TunnelHealthWarning?>(null)
        val tunnelHealthWarning: StateFlow<TunnelHealthWarning?> = _tunnelHealthWarning.asStateFlow()

        // Diagnostics streams
        val lastGeneratedConfig = MutableStateFlow("")
        val singBoxPid = MutableStateFlow(-1)
        val singBoxLastOutput = MutableStateFlow("")
        val singBoxOutputLog = MutableStateFlow<List<String>>(emptyList())
        val singBoxVersion = MutableStateFlow("Неизвестно")
        val tunFd = MutableStateFlow(-1)
        val activeMtu = MutableStateFlow(MtuDetector.DEFAULT_FALLBACK_MTU)
        val activeMtuSummary = MutableStateFlow("Авто")
        val activeLocalDns = MutableStateFlow("")

        // Live session telemetry
        val rxSpeedBytesPerSec = MutableStateFlow(0L)
        val txSpeedBytesPerSec = MutableStateFlow(0L)
        val sessionRxBytes = MutableStateFlow(0L)
        val sessionTxBytes = MutableStateFlow(0L)
        val connectedSinceMs = MutableStateFlow<Long?>(null)

        private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[;\\d]*m")

        fun clearLastError() {
            _lastError.value = null
        }

        fun clearTunnelHealthWarning() {
            _tunnelHealthWarning.value = null
        }

        fun reportTunnelHealthWarning(warning: TunnelHealthWarning) {
            _tunnelHealthWarning.value = warning
        }

        internal fun stripAnsiCodes(text: String): String {
            return ANSI_ESCAPE_REGEX.replace(text, "").trim()
        }

        /**
         * Determines whether a network capability change should trigger a soft tunnel
         * reconfiguration (e.g. Wi-Fi -> 4G/5G changing local DNS or optimal MTU).
         */
        internal fun shouldReconfigureOnNetworkChange(
            previousMtu: Int,
            newMtu: Int,
            previousLocalDns: String,
            newLocalDns: String
        ): Boolean {
            if (newMtu != previousMtu) return true
            if (newLocalDns.isNotBlank() && previousLocalDns.isNotBlank() && newLocalDns != previousLocalDns) {
                return true
            }
            return false
        }

        internal fun isAlwaysOnStartAction(action: String?): Boolean {
            return action == null || action == SERVICE_INTERFACE
        }

        internal fun buildHevTunnelConfig(
            socksPort: Int = LOCAL_PROXY_PORT,
            blockIpv6: Boolean = true,
            logFilePath: String? = null,
            mtu: Int = MtuDetector.DEFAULT_FALLBACK_MTU
        ): String {
            val safeMtu = mtu.coerceIn(MtuDetector.MIN_MTU, MtuDetector.MAX_MTU)
            return buildString {
                appendLine("misc:")
                appendLine("  task-stack-size: 86016")
                appendLine("  log-level: 'error'")
                if (!logFilePath.isNullOrBlank()) {
                    appendLine("  log-file: '$logFilePath'")
                }
                appendLine("tunnel:")
                appendLine("  mtu: $safeMtu")
                appendLine("  ipv4: '172.19.0.1'")
                if (blockIpv6) {
                    appendLine("  ipv6: 'fd00:1::1'")
                }
                appendLine("socks5:")
                appendLine("  address: '127.0.0.1'")
                appendLine("  port: $socksPort")
                append("  udp: 'udp'")
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serviceMutex = Mutex()
    private lateinit var coreManager: CoreProcessManager

    private var vpnInterface: ParcelFileDescriptor? = null
    private var hevLogReaderJob: Job? = null
    private var trafficMonitorJob: Job? = null
    private var networkReconfigureJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var currentLaunchParams: LaunchParams? = null

    @Volatile
    private var isIntentionalStop = false

    override fun onCreate() {
        super.onCreate()
        VpnLogger.init(applicationContext)
        coreManager = CoreProcessManager(applicationContext, serviceScope)
        VpnLogger.logAction("Сервис", "VPN-сервис инициализирован.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        when {
            action == ACTION_STOP -> {
                serviceScope.launch {
                    serviceMutex.withLock {
                        stopVpnInternal(stopServiceAfter = true, reason = "user_stop")
                    }
                }
            }
            action == ACTION_RESTART -> {
                val params = extractLaunchParams(intent)
                _selectedMode.value = params.routingMode
                startForegroundWithStatus("Перезапуск туннеля...")
                serviceScope.launch {
                    serviceMutex.withLock {
                        VpnLogger.logAction("Сервис", "Перезапуск VPN с обновлёнными параметрами...")
                        stopVpnInternal(stopServiceAfter = false, reason = "restart")
                        delay(250)
                        startVpnInternal(params)
                    }
                }
            }
            action == ACTION_START -> {
                val params = extractLaunchParams(intent)
                _selectedMode.value = params.routingMode
                startForegroundWithStatus("Подключение к серверу...")
                serviceScope.launch {
                    serviceMutex.withLock {
                        startVpnInternal(params)
                    }
                }
            }
            isAlwaysOnStartAction(action) -> {
                // Triggered by Android Always-on VPN or OS service recreation
                startForegroundWithStatus("Восстановление VPN (Always-on)...")
                serviceScope.launch {
                    serviceMutex.withLock {
                        if (_vpnState.value != ConnectionStatus.DISCONNECTED) return@withLock
                        val settings = VlessPreferencesRepository(applicationContext).settingsFlow.first()
                        val params = LaunchParams(
                            profileId = -1L,
                            routingMode = settings.routingMode,
                            dnsLeak = true,
                            blockIpv6 = true,
                            configuredMtu = MtuDetector.AUTO_MTU
                        )
                        _selectedMode.value = params.routingMode
                        VpnLogger.logAction("Always-on", "Системный запуск VPN (режим ${params.routingMode})")
                        startVpnInternal(params)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun extractLaunchParams(intent: Intent?): LaunchParams {
        return LaunchParams(
            profileId = intent?.getLongExtra(EXTRA_PROFILE_ID, -1L) ?: -1L,
            routingMode = intent?.getStringExtra(EXTRA_ROUTING_MODE) ?: "RULE",
            dnsLeak = true,
            blockIpv6 = true,
            configuredMtu = intent?.getIntExtra(EXTRA_MTU, MtuDetector.AUTO_MTU) ?: MtuDetector.AUTO_MTU
        )
    }

    private fun startForegroundWithStatus(statusText: String) {
        VpnNotificationHelper.ensureServiceChannel(this)
        startForeground(
            VpnNotificationHelper.SERVICE_NOTIFICATION_ID,
            VpnNotificationHelper.buildServiceNotification(this, statusText)
        )
    }

    private suspend fun startVpnInternal(params: LaunchParams) {
        if (_vpnState.value != ConnectionStatus.DISCONNECTED) {
            VpnLogger.logAction("Сервис", "Запуск пропущен — текущее состояние: ${_vpnState.value}")
            return
        }

        val connectStartedAtMs = System.currentTimeMillis()
        isIntentionalStop = false
        currentLaunchParams = params
        _lastError.value = null
        _tunnelHealthWarning.value = null
        singBoxLastOutput.value = ""
        singBoxOutputLog.value = emptyList()
        _vpnState.value = ConnectionStatus.CONNECTING
        VlessTileService.requestTileUpdate(applicationContext)

        val mtuResult = MtuDetector.detect(applicationContext, params.configuredMtu)
        activeMtu.value = mtuResult.mtu
        activeMtuSummary.value = mtuResult.formatSummary()
        AppTelemetry.updateVpnEnvironment(
            state = "CONNECTING",
            routingMode = params.routingMode,
            activeMtu = mtuResult.mtu,
            lastError = "none"
        )
        VpnLogger.logAction(
            "VPN",
            "Запуск (режим: ${params.routingMode}, DNS-защита: ${params.dnsLeak}, IPv6-блок: ${params.blockIpv6}, MTU: ${mtuResult.formatSummary()})"
        )
        VpnNotificationHelper.updateServiceNotification(this, "Подключение к серверу...")

        try {
            val db = AppDatabase.getDatabase(applicationContext)
            val profile = if (params.profileId > 0) {
                db.profileDao().getProfileById(params.profileId)
            } else {
                db.profileDao().getSelectedProfile()
            }

            if (profile == null) {
                failAndStop("Профиль подключения не найден. Добавьте сервер во вкладке «Профили».", stage = "profile_missing")
                return
            }

            _activeProfile.value = profile
            val useXray = profile.usesXrayCore
            val coreName = if (useXray) "Xray-core" else "sing-box"
            VpnLogger.logAction("VPN", "Профиль: ${profile.name} (${profile.protocolBadge} -> $coreName)")

            // 1. Resolve server IP before raising TUN
            val serverIp = resolveServerIp(profile.server)

            // 2. Load routing rules and resolve installed Per-App targets
            val rules = db.routingRuleDao().getAllRules()
            val isRuleMode = params.routingMode.equals("RULE", ignoreCase = true)
            val installedProxyApps = if (isRuleMode) {
                rules.filter {
                    it.type == RoutingRule.TYPE_PROCESS &&
                        it.action == RoutingRule.ACTION_PROXY &&
                        !it.value.equals(packageName, ignoreCase = true) &&
                        isPackageInstalled(it.value)
                }
            } else {
                emptyList()
            }
            val effectivePerAppProxy = isRuleMode && installedProxyApps.isNotEmpty()

            val localDnsIp = detectUnderlyingIpv4Dns()
            activeLocalDns.value = localDnsIp
            if (localDnsIp.isNotEmpty()) {
                VpnLogger.logAction("Сеть", "Локальный DNS: $localDnsIp")
            }

            AppTelemetry.updateVpnEnvironment(
                coreEngine = coreName,
                protocol = "${profile.protocolBadge}/${profile.type}/${profile.security}",
                selectedAppsCount = installedProxyApps.size
            )
            AppTelemetry.trackEvent(
                "vpn_connect_attempt",
                mapOf(
                    "routing_mode" to params.routingMode,
                    "core" to coreName,
                    "protocol" to profile.protocolBadge,
                    "transport" to profile.type,
                    "security" to profile.security,
                    "mtu" to mtuResult.mtu,
                    "network_transport" to mtuResult.transportLabel,
                    "selected_apps_count" to installedProxyApps.size,
                    "effective_per_app" to effectivePerAppProxy,
                    "has_local_dns" to localDnsIp.isNotEmpty(),
                    "has_server_ip" to serverIp.isNotEmpty()
                )
            )

            // 3. Prepare assets & generate core JSON config
            val xrayAssetDir = if (useXray) coreManager.prepareXrayGeoAssets() else null
            val hasGeoAssets = xrayAssetDir != null &&
                File(xrayAssetDir, "geoip.dat").exists() &&
                File(xrayAssetDir, "geosite.dat").exists()

            val configJson = if (useXray) {
                XrayConfigGenerator.generate(
                    profile = profile,
                    routingMode = params.routingMode,
                    rules = rules,
                    dnsLeakProtection = params.dnsLeak,
                    blockIpv6 = params.blockIpv6,
                    serverIp = serverIp,
                    hasGeoAssets = hasGeoAssets,
                    effectivePerAppProxy = effectivePerAppProxy,
                    localDnsIp = localDnsIp
                )
            } else {
                SingBoxConfigGenerator.generate(
                    profile = profile,
                    routingMode = params.routingMode,
                    rules = rules,
                    dnsLeakProtection = params.dnsLeak,
                    blockIpv6 = params.blockIpv6,
                    serverIp = serverIp,
                    effectivePerAppProxy = effectivePerAppProxy,
                    localDnsIp = localDnsIp
                )
            }
            lastGeneratedConfig.value = configJson

            val configFile = File(filesDir, if (useXray) "xray_config.json" else "sing_box_config.json")
            FileOutputStream(configFile).use { out -> out.write(configJson.toByteArray()) }

            // 4. Locate and launch core binary
            val binaryFile = coreManager.locateCoreBinary(useXray)
            if (binaryFile == null || !binaryFile.exists()) {
                val abis = Build.SUPPORTED_ABIS.joinToString(", ")
                val abiHint = if (useXray) {
                    " Для XHTTP (Xray-core) поддерживаются arm64-v8a и x86_64."
                } else ""
                failAndStop("Не найден бинарник $coreName для архитектуры ($abis).$abiHint", stage = "binary_missing")
                return
            }

            val versionStr = coreManager.queryVersion(binaryFile, useXray)
            singBoxVersion.value = versionStr

            val started = coreManager.start(
                binary = binaryFile,
                configFile = configFile,
                coreName = coreName,
                xrayAssetDir = xrayAssetDir,
                onPidResolved = { pid -> singBoxPid.value = pid },
                onOutputLine = { cleanLine ->
                    VpnLogger.log("[Core] $cleanLine")
                    singBoxLastOutput.value = cleanLine
                    singBoxOutputLog.update { current -> (current + cleanLine).takeLast(80) }
                    TunnelHealthClassifier.classifyLogLine(cleanLine)?.let { warning ->
                        val previousCode = _tunnelHealthWarning.value?.code
                        _tunnelHealthWarning.value = warning
                        if (previousCode != warning.code) {
                            AppTelemetry.trackError(
                                groupId = "tunnel_health_${warning.code.name.lowercase()}",
                                message = "${warning.title}: ${warning.message}",
                                extras = mapOf(
                                    "core" to coreName,
                                    "core_version" to versionStr,
                                    "warning_code" to warning.code.name,
                                    "routing_mode" to params.routingMode
                                ),
                                recentLogs = singBoxOutputLog.value
                            )
                        }
                    }
                },
                onUnexpectedExit = { exitCode ->
                    if (!isIntentionalStop && _vpnState.value != ConnectionStatus.DISCONNECTED) {
                        val tail = singBoxLastOutput.value
                        val msg = if (tail.isNotEmpty()) {
                            "Ядро $coreName завершилось с ошибкой (код $exitCode): $tail"
                        } else {
                            "Ядро $coreName аварийно завершилось (код $exitCode)."
                        }
                        VpnLogger.logError("Ядро", msg)
                        _lastError.value = msg
                        val uptimeSec = connectedSinceMs.value?.let { (System.currentTimeMillis() - it) / 1000L } ?: 0L
                        AppTelemetry.trackError(
                            groupId = "core_unexpected_exit",
                            message = msg,
                            extras = mapOf(
                                "core" to coreName,
                                "core_version" to versionStr,
                                "exit_code" to exitCode,
                                "uptime_sec" to uptimeSec,
                                "routing_mode" to params.routingMode
                            ),
                            recentLogs = singBoxOutputLog.value
                        )
                        serviceScope.launch {
                            serviceMutex.withLock {
                                stopVpnInternal(stopServiceAfter = true, reason = "core_crash")
                            }
                        }
                    }
                }
            )
            if (!started) {
                failAndStop("Не удалось запустить процесс $coreName.", stage = "core_start_failed")
                return
            }

            // Wait for local proxy socket readiness
            if (!coreManager.waitForLocalProxyReady(LOCAL_PROXY_PORT, timeoutMs = 3500L)) {
                if (!coreManager.isRunning) delay(100)
                val tail = singBoxLastOutput.value
                val msg = if (tail.isNotEmpty()) {
                    "Ядро $coreName не запустилось: $tail"
                } else {
                    "Ядро $coreName не смогло открыть локальный порт $LOCAL_PROXY_PORT."
                }
                failAndStop(msg, stage = "socks_port_timeout")
                return
            }

            // 5. Expand Per-App companions and establish TUN
            val allowedResolution = if (effectivePerAppProxy) {
                AppDependencyResolver.expandAllowedPackages(
                    selectedPackages = installedProxyApps.map { it.value },
                    isInstalled = { pkg -> !pkg.equals(packageName, ignoreCase = true) && isPackageInstalled(pkg) }
                )
            } else {
                AppDependencyResolver.ResolutionResult(emptyList(), emptyList())
            }
            if (allowedResolution.companionPackages.isNotEmpty()) {
                VpnLogger.logAction("Per-App", "Автозависимости: ${allowedResolution.companionPackages.joinToString(", ")}")
            }

            establishTun(
                profile = profile,
                serverIp = serverIp,
                routingMode = params.routingMode,
                rules = rules,
                allowedPackages = allowedResolution.allPackages,
                companionPackages = allowedResolution.companionPackages.toSet(),
                blockIpv6 = params.blockIpv6,
                mtu = mtuResult.mtu
            )

            val pfd = vpnInterface ?: run {
                failAndStop("Не удалось создать TUN-интерфейс.", stage = "tun_establish_failed")
                return
            }
            val fdNum = pfd.fd
            tunFd.value = fdNum

            // 6. Launch tun2socks (HevTunnel)
            val hevConfigFile = File(filesDir, "hev_tunnel.yml")
            val hevLogFile = File(filesDir, "hev_tunnel.log")
            runCatching { if (hevLogFile.exists()) hevLogFile.writeText("") }
            hevConfigFile.writeText(
                buildHevTunnelConfig(
                    socksPort = LOCAL_PROXY_PORT,
                    blockIpv6 = params.blockIpv6,
                    logFilePath = hevLogFile.absolutePath,
                    mtu = mtuResult.mtu
                )
            )

            try {
                org.amnezia.awg.hevtunnel.TProxyService.TProxyStartService(hevConfigFile.absolutePath, fdNum)
                startHevLogMonitor(hevLogFile)
            } catch (e: Throwable) {
                failAndStop("Ошибка запуска tun2socks: ${e.message}", stage = "hevtunnel_start_failed", throwable = e)
                return
            }

            _vpnState.value = ConnectionStatus.CONNECTED
            connectedSinceMs.value = System.currentTimeMillis()
            serviceScope.launch {
                runCatching { VlessPreferencesRepository(applicationContext).setWasVpnActive(true) }
            }
            VlessTileService.requestTileUpdate(applicationContext)
            val modeLabel = if (params.routingMode.equals("GLOBAL", ignoreCase = true)) "Весь трафик" else "Приложения"
            val connectDurationMs = (System.currentTimeMillis() - connectStartedAtMs).coerceAtLeast(0L)
            AppTelemetry.updateVpnEnvironment(
                state = "CONNECTED",
                routingMode = params.routingMode,
                coreEngine = coreName,
                selectedAppsCount = allowedResolution.primaryPackages.size,
                activeMtu = mtuResult.mtu
            )
            AppTelemetry.trackEvent(
                "vpn_connect_success",
                mapOf(
                    "core" to coreName,
                    "core_version" to versionStr,
                    "protocol" to profile.protocolBadge,
                    "transport" to profile.type,
                    "security" to profile.security,
                    "routing_mode" to params.routingMode,
                    "connect_ms" to connectDurationMs,
                    "mtu" to mtuResult.mtu,
                    "network_transport" to mtuResult.transportLabel,
                    "allowed_apps_count" to allowedResolution.primaryPackages.size,
                    "companion_apps_count" to allowedResolution.companionPackages.size,
                    "allowed_packages" to allowedResolution.primaryPackages,
                    "companion_packages" to allowedResolution.companionPackages
                )
            )
            VpnLogger.logAction("VPN", "Подключено ($coreName) • ${profile.name} • $modeLabel • MTU ${mtuResult.mtu}")
            VpnNotificationHelper.updateServiceNotification(this, "Подключено • ${profile.name} ($modeLabel)")
            startTrafficMonitor(profile.name, modeLabel)
            registerNetworkMonitor()
        } catch (e: Exception) {
            failAndStop("Сбой подключения: ${e.message ?: "неизвестная ошибка"}", stage = "unexpected_exception", throwable = e)
        }
    }

    private fun failAndStop(message: String, stage: String = "unknown", throwable: Throwable? = null) {
        VpnLogger.logError("VPN", message, throwable)
        _lastError.value = message
        val prof = _activeProfile.value
        AppTelemetry.trackError(
            groupId = "vpn_connect_failure_$stage",
            message = message,
            throwable = throwable,
            extras = mapOf(
                "stage" to stage,
                "routing_mode" to (currentLaunchParams?.routingMode ?: "RULE"),
                "core" to (prof?.coreEngineLabel ?: "unknown"),
                "protocol" to (prof?.protocolBadge ?: "unknown"),
                "transport" to (prof?.type ?: "unknown"),
                "security" to (prof?.security ?: "unknown"),
                "mtu" to activeMtu.value
            ),
            recentLogs = singBoxOutputLog.value
        )
        stopVpnInternal(stopServiceAfter = true, reason = "error_$stage")
    }

    private fun resolveServerIp(server: String): String {
        return try {
            val addresses = InetAddress.getAllByName(server)
            if (addresses.isNotEmpty()) {
                val ip = addresses.firstOrNull { it is java.net.Inet4Address }?.hostAddress
                    ?: addresses[0].hostAddress.orEmpty()
                VpnLogger.logAction("Сеть", "IP сервера $server -> $ip")
                ip
            } else ""
        } catch (e: Exception) {
            VpnLogger.log("Предупреждение: не удалось разрешить IP сервера: ${e.message}")
            ""
        }
    }

    private fun establishTun(
        profile: VlessProfile,
        serverIp: String,
        routingMode: String,
        rules: List<RoutingRule>,
        allowedPackages: List<String>,
        companionPackages: Set<String> = emptySet(),
        blockIpv6: Boolean,
        mtu: Int
    ) {
        val safeMtu = mtu.coerceIn(MtuDetector.MIN_MTU, MtuDetector.MAX_MTU)
        val builder = Builder()
            .setSession(profile.name)
            .setMtu(safeMtu)
            .addAddress("172.19.0.1", 30)
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")
            .addRoute("0.0.0.0", 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        if (blockIpv6) {
            runCatching {
                builder.addAddress("fd00:1::1", 126)
                builder.addRoute("::", 0)
            }.onFailure { e ->
                VpnLogger.log("Предупреждение: IPv6-ловушка TUN: ${e.message}")
            }
        }

        val isRuleMode = routingMode.equals("RULE", ignoreCase = true)
        val directAppRules = if (isRuleMode) {
            rules.filter { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_DIRECT }
        } else emptyList()

        var allowedCount = 0
        if (isRuleMode && allowedPackages.isNotEmpty()) {
            for (pkg in allowedPackages) {
                if (pkg.equals(packageName, ignoreCase = true)) continue
                runCatching {
                    builder.addAllowedApplication(pkg)
                    allowedCount++
                }.onFailure { e ->
                    VpnLogger.log("Предупреждение: не удалось добавить '$pkg' в VPN: ${e.message}")
                }
            }
            if (allowedCount > 0) {
                VpnLogger.logAction("Per-App", "Белый список: $allowedCount прил. в VPN (${companionPackages.size} системн.)")
            }
        }

        if (allowedCount == 0) {
            runCatching { builder.addDisallowedApplication(packageName) }
            if (isRuleMode && directAppRules.isNotEmpty()) {
                for (rule in directAppRules) {
                    runCatching { builder.addDisallowedApplication(rule.value) }
                }
            }
        }

        if (serverIp.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val prefixLen = if (serverIp.contains(":")) 128 else 32
                val method = builder.javaClass.getMethod(
                    "addRouteExcludeAddress",
                    InetAddress::class.java,
                    Int::class.javaPrimitiveType
                )
                method.invoke(builder, InetAddress.getByName(serverIp), prefixLen)
            } catch (ex: Exception) {
                Log.w(TAG, "addRouteExcludeAddress unavailable: ${ex.message}")
            }
        }

        vpnInterface = builder.establish()
            ?: throw IllegalStateException("Система отклонила создание TUN-интерфейса (нет разрешения VPN).")
    }

    private fun stopVpnInternal(stopServiceAfter: Boolean, reason: String = "stop") {
        if (_vpnState.value == ConnectionStatus.DISCONNECTED && !coreManager.hasProcess() && vpnInterface == null) {
            if (stopServiceAfter) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }

        val sessionDurationSec = connectedSinceMs.value?.let { ((System.currentTimeMillis() - it) / 1000L).coerceAtLeast(0L) } ?: 0L
        val finalRx = sessionRxBytes.value
        val finalTx = sessionTxBytes.value
        val endingProfile = _activeProfile.value
        val wasConnected = _vpnState.value == ConnectionStatus.CONNECTED

        isIntentionalStop = true
        _vpnState.value = ConnectionStatus.DISCONNECTING
        VlessTileService.requestTileUpdate(applicationContext)
        VpnLogger.logAction("VPN", "Отключение туннеля ($reason)...")

        networkReconfigureJob?.cancel()
        networkReconfigureJob = null
        unregisterNetworkMonitor()

        trafficMonitorJob?.cancel()
        trafficMonitorJob = null
        rxSpeedBytesPerSec.value = 0L
        txSpeedBytesPerSec.value = 0L
        sessionRxBytes.value = 0L
        sessionTxBytes.value = 0L
        connectedSinceMs.value = null

        hevLogReaderJob?.cancel()
        hevLogReaderJob = null

        runCatching { org.amnezia.awg.hevtunnel.TProxyService.TProxyStopService() }
        coreManager.stop()
        runCatching { vpnInterface?.close() }
        vpnInterface = null

        lastGeneratedConfig.value = ""
        singBoxPid.value = -1
        singBoxLastOutput.value = ""
        singBoxOutputLog.value = emptyList()
        singBoxVersion.value = "Неизвестно"
        tunFd.value = -1
        activeLocalDns.value = ""

        _activeProfile.value = null
        _tunnelHealthWarning.value = null
        _vpnState.value = ConnectionStatus.DISCONNECTED
        if (reason == "user_stop" || reason == "revoked" || reason.startsWith("error_")) {
            serviceScope.launch {
                runCatching { VlessPreferencesRepository(applicationContext).setWasVpnActive(false) }
            }
        }
        VlessTileService.requestTileUpdate(applicationContext)
        VpnLogger.logAction("VPN", "Туннель отключён.")

        AppTelemetry.updateVpnEnvironment(state = "DISCONNECTED")
        if (wasConnected || sessionDurationSec > 0L) {
            AppTelemetry.trackEvent(
                "vpn_session_end",
                mapOf(
                    "reason" to reason,
                    "duration_sec" to sessionDurationSec,
                    "rx_kb" to (finalRx / 1024L),
                    "tx_kb" to (finalTx / 1024L),
                    "core" to (endingProfile?.coreEngineLabel ?: "unknown"),
                    "protocol" to (endingProfile?.protocolBadge ?: "unknown"),
                    "routing_mode" to (currentLaunchParams?.routingMode ?: "RULE")
                )
            )
        }
        AppTelemetry.flushLogBuffer(trigger = "vpn_stop_$reason")

        if (stopServiceAfter) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun registerNetworkMonitor() {
        unregisterNetworkMonitor()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                if (!networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
                scheduleNetworkAdaptationCheck()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
                val caps = cm.getNetworkCapabilities(network) ?: return
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                scheduleNetworkAdaptationCheck()
            }
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (e: Exception) {
            Log.d(TAG, "Unable to register network monitor: ${e.message}")
        }
    }

    private fun scheduleNetworkAdaptationCheck() {
        if (isIntentionalStop || _vpnState.value != ConnectionStatus.CONNECTED) return
        val params = currentLaunchParams ?: return
        networkReconfigureJob?.cancel()
        networkReconfigureJob = serviceScope.launch {
            delay(NETWORK_CHANGE_DEBOUNCE_MS)
            if (isIntentionalStop || _vpnState.value != ConnectionStatus.CONNECTED) return@launch
            val detectedMtu = MtuDetector.detect(applicationContext, params.configuredMtu)
            val detectedDns = detectUnderlyingIpv4Dns()
            val needsRestart = shouldReconfigureOnNetworkChange(
                previousMtu = activeMtu.value,
                newMtu = detectedMtu.mtu,
                previousLocalDns = activeLocalDns.value,
                newLocalDns = detectedDns
            )
            if (needsRestart) {
                val oldMtu = activeMtu.value
                val dnsChanged = activeLocalDns.value != detectedDns
                AppTelemetry.trackEvent(
                    "network_change_reconfigure",
                    mapOf(
                        "old_mtu" to oldMtu,
                        "new_mtu" to detectedMtu.mtu,
                        "network_transport" to detectedMtu.transportLabel,
                        "dns_changed" to dnsChanged
                    )
                )
                VpnLogger.logAction(
                    "Сеть",
                    "Смена сети (${detectedMtu.transportLabel}): автоперенастройка туннеля (MTU $oldMtu -> ${detectedMtu.mtu}, DNS ${activeLocalDns.value.ifEmpty { "н/д" }} -> ${detectedDns.ifEmpty { "н/д" }})"
                )
                serviceMutex.withLock {
                    if (isIntentionalStop || _vpnState.value != ConnectionStatus.CONNECTED) return@withLock
                    stopVpnInternal(stopServiceAfter = false, reason = "network_reconfig")
                    delay(250)
                    startVpnInternal(params)
                }
            }
        }
    }

    private fun unregisterNetworkMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun startTrafficMonitor(profileName: String, modeLabel: String) {
        trafficMonitorJob?.cancel()
        rxSpeedBytesPerSec.value = 0L
        txSpeedBytesPerSec.value = 0L
        sessionRxBytes.value = 0L
        sessionTxBytes.value = 0L

        trafficMonitorJob = serviceScope.launch {
            val uid = android.os.Process.myUid()
            val baselineRx = TrafficStats.getUidRxBytes(uid)
            val baselineTx = TrafficStats.getUidTxBytes(uid)
            var lastRx = if (baselineRx >= 0L) baselineRx else 0L
            var lastTx = if (baselineTx >= 0L) baselineTx else 0L
            var tick = 0

            while (_vpnState.value == ConnectionStatus.CONNECTED) {
                delay(1000L)
                if (_vpnState.value != ConnectionStatus.CONNECTED) break

                val curRxRaw = TrafficStats.getUidRxBytes(uid)
                val curTxRaw = TrafficStats.getUidTxBytes(uid)

                if (curRxRaw >= 0L && curTxRaw >= 0L) {
                    val deltaRx = (curRxRaw - lastRx).coerceAtLeast(0L)
                    val deltaTx = (curTxRaw - lastTx).coerceAtLeast(0L)
                    rxSpeedBytesPerSec.value = deltaRx
                    txSpeedBytesPerSec.value = deltaTx
                    sessionRxBytes.value = if (baselineRx >= 0L) (curRxRaw - baselineRx).coerceAtLeast(0L) else sessionRxBytes.value + deltaRx
                    sessionTxBytes.value = if (baselineTx >= 0L) (curTxRaw - baselineTx).coerceAtLeast(0L) else sessionTxBytes.value + deltaTx
                    lastRx = curRxRaw
                    lastTx = curTxRaw

                    tick++
                    if (tick % 3 == 0) {
                        val rxStr = TrafficFormatter.formatSpeed(deltaRx)
                        val txStr = TrafficFormatter.formatSpeed(deltaTx)
                        VpnNotificationHelper.updateServiceNotification(
                            this@VlessVpnService,
                            "$profileName ($modeLabel) • ↓ $rxStr ↑ $txStr"
                        )
                    }
                }
            }
        }
    }

    private fun startHevLogMonitor(logFile: File) {
        hevLogReaderJob?.cancel()
        hevLogReaderJob = serviceScope.launch {
            var reportedLines = 0
            while (_vpnState.value == ConnectionStatus.CONNECTED || _vpnState.value == ConnectionStatus.CONNECTING) {
                runCatching {
                    if (logFile.exists()) {
                        val lines = logFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }
                        if (lines.size > reportedLines) {
                            for (line in lines.subList(reportedLines, lines.size)) {
                                val entry = "[HevTunnel] $line"
                                VpnLogger.log(entry)
                                singBoxOutputLog.update { current -> (current + entry).takeLast(80) }
                            }
                            reportedLines = lines.size
                        }
                    }
                }
                delay(1500L)
            }
        }
    }

    private fun detectUnderlyingIpv4Dns(): String {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return ""
            val activeNet = cm.activeNetwork
            val candidates = buildList {
                if (activeNet != null) add(activeNet)
                @Suppress("DEPRECATION")
                cm.allNetworks.forEach { if (it != activeNet) add(it) }
            }
            for (net in candidates) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                val linkProps = cm.getLinkProperties(net) ?: continue
                val ipv4Dns = linkProps.dnsServers
                    .filterIsInstance<java.net.Inet4Address>()
                    .mapNotNull { it.hostAddress }
                    .firstOrNull { ip ->
                        !ip.startsWith("127.") && !ip.startsWith("0.") && !ip.startsWith("169.254.")
                    }
                if (!ipv4Dns.isNullOrBlank()) return ipv4Dns
            }
            ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(pkg, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun onRevoke() {
        VpnLogger.logAction("VPN", "Системное разрешение VPN отозвано.")
        AppTelemetry.trackEvent("vpn_permission_revoked")
        serviceScope.launch {
            serviceMutex.withLock {
                stopVpnInternal(stopServiceAfter = true, reason = "revoked")
            }
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        isIntentionalStop = true
        networkReconfigureJob?.cancel()
        unregisterNetworkMonitor()
        trafficMonitorJob?.cancel()
        hevLogReaderJob?.cancel()
        rxSpeedBytesPerSec.value = 0L
        txSpeedBytesPerSec.value = 0L
        sessionRxBytes.value = 0L
        sessionTxBytes.value = 0L
        connectedSinceMs.value = null
        runCatching { org.amnezia.awg.hevtunnel.TProxyService.TProxyStopService() }
        if (::coreManager.isInitialized) coreManager.stop()
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        _activeProfile.value = null
        _tunnelHealthWarning.value = null
        _vpnState.value = ConnectionStatus.DISCONNECTED
        VlessTileService.requestTileUpdate(applicationContext)
        serviceScope.cancel()
        super.onDestroy()
    }
}
