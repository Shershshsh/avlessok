package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import androidx.core.app.NotificationCompat
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.example.config.SingBoxConfigGenerator
import com.example.config.XrayConfigGenerator
import com.example.data.AppDatabase
import com.example.data.AppDependencyResolver
import com.example.data.RoutingRule
import com.example.data.VlessProfile
import com.example.log.VpnLogger
import com.example.network.MtuDetector
import com.example.network.TrafficFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

class VlessVpnService : VpnService() {

    enum class ConnectionStatus {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        DISCONNECTING
    }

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
        private const val NOTIFICATION_ID = 48291
        private const val CHANNEL_ID = "vless_vpn_service_channel"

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

        // Diagnostics fields
        val lastGeneratedConfig = MutableStateFlow("")
        val singBoxPid = MutableStateFlow(-1)
        val singBoxLastOutput = MutableStateFlow("")
        val singBoxOutputLog = MutableStateFlow<List<String>>(emptyList())
        val singBoxVersion = MutableStateFlow("Неизвестно")
        val tunFd = MutableStateFlow(-1)
        val activeMtu = MutableStateFlow(MtuDetector.DEFAULT_FALLBACK_MTU)
        val activeMtuSummary = MutableStateFlow("Авто")

        // Real-time traffic & session telemetry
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

    private var vpnInterface: ParcelFileDescriptor? = null
    private var coreProcess: Process? = null
    private var logReaderJob: Job? = null
    private var hevLogReaderJob: Job? = null
    private var trafficMonitorJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var isIntentionalStop = false

    override fun onCreate() {
        super.onCreate()
        VpnLogger.log("VPN-сервис инициализирован.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            val profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1)
            val routingMode = intent.getStringExtra(EXTRA_ROUTING_MODE) ?: "RULE"
            val dnsLeak = intent.getBooleanExtra(EXTRA_DNS_LEAK, true)
            val blockIpv6 = intent.getBooleanExtra(EXTRA_BLOCK_IPV6, true)
            val configuredMtu = intent.getIntExtra(EXTRA_MTU, MtuDetector.AUTO_MTU)

            when (intent.action) {
                ACTION_START -> {
                    _selectedMode.value = routingMode
                    createNotificationChannel()
                    startForeground(NOTIFICATION_ID, buildNotification("Подключение к серверу..."))
                    serviceScope.launch {
                        serviceMutex.withLock {
                            startVpnInternal(profileId, routingMode, dnsLeak, blockIpv6, configuredMtu)
                        }
                    }
                }
                ACTION_RESTART -> {
                    _selectedMode.value = routingMode
                    createNotificationChannel()
                    startForeground(NOTIFICATION_ID, buildNotification("Перезапуск туннеля..."))
                    serviceScope.launch {
                        serviceMutex.withLock {
                            VpnLogger.log("Автоматический перезапуск VPN с обновленными параметрами...")
                            stopVpnInternal(stopServiceAfter = false)
                            delay(250)
                            startVpnInternal(profileId, routingMode, dnsLeak, blockIpv6, configuredMtu)
                        }
                    }
                }
                ACTION_STOP -> {
                    serviceScope.launch {
                        serviceMutex.withLock {
                            stopVpnInternal(stopServiceAfter = true)
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun startVpnInternal(
        profileId: Long,
        routingMode: String,
        dnsLeak: Boolean,
        blockIpv6: Boolean,
        configuredMtu: Int
    ) {
        if (_vpnState.value != ConnectionStatus.DISCONNECTED) {
            VpnLogger.log("VPN уже активен или меняет состояние: ${_vpnState.value}")
            return
        }

        isIntentionalStop = false
        _lastError.value = null
        _tunnelHealthWarning.value = null
        _vpnState.value = ConnectionStatus.CONNECTING
        VlessTileService.requestTileUpdate(applicationContext)

        val mtuResult = MtuDetector.detect(applicationContext, configuredMtu)
        activeMtu.value = mtuResult.mtu
        activeMtuSummary.value = mtuResult.formatSummary()
        VpnLogger.log("Запуск VPN-подключения (режим: $routingMode, DNS-защита: $dnsLeak, блок IPv6: $blockIpv6, MTU: ${mtuResult.formatSummary()})...")
        updateNotification("Подключение к серверу...")

        try {
            val db = AppDatabase.getDatabase(applicationContext)
            val profile = if (profileId > 0) {
                db.profileDao().getProfileById(profileId)
            } else {
                db.profileDao().getSelectedProfile()
            }

            if (profile == null) {
                val msg = "Профиль подключения не найден в базе данных."
                VpnLogger.log("ОШИБКА: $msg")
                _lastError.value = msg
                stopVpnInternal(stopServiceAfter = true)
                return
            }

            _activeProfile.value = profile
            val useXray = profile.usesXrayCore
            val coreName = if (useXray) "Xray-core" else "sing-box"
            VpnLogger.log("Активный профиль: ${profile.name} (${profile.protocolBadge} -> ядро $coreName)")

            // 1. Resolve Server Address IP in Background
            var serverIp = ""
            try {
                val addresses = InetAddress.getAllByName(profile.server)
                if (addresses.isNotEmpty()) {
                    serverIp = addresses.firstOrNull { it is java.net.Inet4Address }?.hostAddress
                        ?: addresses[0].hostAddress
                        ?: ""
                    VpnLogger.log("IP сервера ${profile.server} -> $serverIp")
                }
            } catch (e: Exception) {
                VpnLogger.log("Предупреждение: не удалось разрешить IP сервера: ${e.message}")
            }

            // 2. Fetch all database routing rules & resolve which Per-App PROXY targets are actually installed
            val rules = db.routingRuleDao().getAllRules()
            val isRuleMode = routingMode.equals("RULE", ignoreCase = true)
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
            val missingProxyAppsCount = if (isRuleMode) {
                rules.count {
                    it.type == RoutingRule.TYPE_PROCESS &&
                        it.action == RoutingRule.ACTION_PROXY &&
                        !it.value.equals(packageName, ignoreCase = true)
                } - installedProxyApps.size
            } else 0
            if (missingProxyAppsCount > 0) {
                VpnLogger.log("Пропущено неустановленных приложений в правилах VPN: $missingProxyAppsCount.")
            }
            val effectivePerAppProxy = isRuleMode && installedProxyApps.isNotEmpty()

            val localDnsIp = detectUnderlyingIpv4Dns()
            if (localDnsIp.isNotEmpty()) {
                VpnLogger.log("Локальный DNS сети: $localDnsIp")
            }

            // 3. Prepare assets & generate core JSON config
            val xrayAssetDir = if (useXray) prepareXrayGeoAssets() else null
            val hasGeoAssets = xrayAssetDir != null &&
                File(xrayAssetDir, "geoip.dat").exists() &&
                File(xrayAssetDir, "geosite.dat").exists()

            val configJson = if (useXray) {
                XrayConfigGenerator.generate(
                    profile = profile,
                    routingMode = routingMode,
                    rules = rules,
                    dnsLeakProtection = dnsLeak,
                    blockIpv6 = blockIpv6,
                    serverIp = serverIp,
                    hasGeoAssets = hasGeoAssets,
                    effectivePerAppProxy = effectivePerAppProxy,
                    localDnsIp = localDnsIp
                )
            } else {
                SingBoxConfigGenerator.generate(
                    profile = profile,
                    routingMode = routingMode,
                    rules = rules,
                    dnsLeakProtection = dnsLeak,
                    blockIpv6 = blockIpv6,
                    serverIp = serverIp,
                    effectivePerAppProxy = effectivePerAppProxy,
                    localDnsIp = localDnsIp
                )
            }
            lastGeneratedConfig.value = configJson

            val configFile = File(filesDir, if (useXray) "xray_config.json" else "sing_box_config.json")
            FileOutputStream(configFile).use { out ->
                out.write(configJson.toByteArray())
            }
            VpnLogger.log("Конфигурация $coreName сохранена (${configJson.length} байт).")

            // 4. Locate and launch core binary (libxray.so for xhttp/splithttp, libsing-box.so otherwise)
            val binaryFile = extractCoreBinary(useXray)
            if (binaryFile == null || !binaryFile.exists()) {
                val abis = Build.SUPPORTED_ABIS.joinToString(", ")
                val abiHint = if (useXray) {
                    " Для XHTTP (Xray-core) поддерживаются arm64-v8a и x86_64; для TCP/WS/gRPC/HTTPUpgrade используется sing-box."
                } else {
                    ""
                }
                val msg = "Не найден исполняемый файл ядра $coreName для архитектуры устройства ($abis).$abiHint"
                VpnLogger.log("ОШИБКА: $msg")
                _lastError.value = msg
                stopVpnInternal(stopServiceAfter = true)
                return
            }

            val versionStr = getCoreVersion(binaryFile, useXray)
            singBoxVersion.value = versionStr
            VpnLogger.log("Версия $coreName: $versionStr")
            executeCoreProcess(binaryFile, configFile, coreName, xrayAssetDir)

            val proc = coreProcess
            if (proc == null) {
                val msg = "Не удалось запустить процесс $coreName."
                VpnLogger.log("ОШИБКА: $msg")
                _lastError.value = msg
                stopVpnInternal(stopServiceAfter = true)
                return
            }

            // Wait for local proxy socket readiness (up to 3s)
            val socketReady = waitForLocalProxyReady(proc, LOCAL_PROXY_PORT, timeoutMs = 3000)
            if (!socketReady) {
                if (!proc.isAlive) {
                    delay(100)
                }
                val tail = singBoxLastOutput.value
                val msg = if (tail.isNotEmpty()) {
                    "Ядро $coreName не запустилось: $tail"
                } else {
                    "Ядро $coreName не смогло открыть локальный порт $LOCAL_PROXY_PORT."
                }
                VpnLogger.log("ОШИБКА: $msg")
                _lastError.value = msg
                stopVpnInternal(stopServiceAfter = true)
                return
            }

            val allowedPackageResolution = if (isRuleMode && installedProxyApps.isNotEmpty()) {
                AppDependencyResolver.expandAllowedPackages(
                    selectedPackages = installedProxyApps.map { it.value },
                    isInstalled = { pkg -> !pkg.equals(packageName, ignoreCase = true) && isPackageInstalled(pkg) }
                )
            } else {
                AppDependencyResolver.ResolutionResult(emptyList(), emptyList())
            }
            if (allowedPackageResolution.companionPackages.isNotEmpty()) {
                VpnLogger.log(
                    "Per-App (автозависимости): добавлены системные сервисы: ${
                        allowedPackageResolution.companionPackages.joinToString(", ")
                    }"
                )
            }

            // 5. Establish the Android VPN TUN interface
            establishTun(
                profile = profile,
                serverIp = serverIp,
                routingMode = routingMode,
                rules = rules,
                allowedPackages = allowedPackageResolution.allPackages,
                companionPackages = allowedPackageResolution.companionPackages.toSet(),
                blockIpv6 = blockIpv6,
                mtu = mtuResult.mtu
            )

            val pfd = vpnInterface
            if (pfd == null) {
                val msg = "Не удалось создать TUN-интерфейс."
                VpnLogger.log("ОШИБКА: $msg")
                _lastError.value = msg
                stopVpnInternal(stopServiceAfter = true)
                return
            }
            val fdNum = pfd.fd
            tunFd.value = fdNum
            VpnLogger.log("TUN-интерфейс поднят (FD=$fdNum, MTU=${mtuResult.mtu})")

            // 6. Launch tun2socks (HevTunnel)
            val hevConfigFile = File(filesDir, "hev_tunnel.yml")
            val hevLogFile = File(filesDir, "hev_tunnel.log")
            try {
                if (hevLogFile.exists()) hevLogFile.writeText("")
            } catch (_: Exception) {
            }
            val hevConfigContent = buildHevTunnelConfig(
                socksPort = LOCAL_PROXY_PORT,
                blockIpv6 = blockIpv6,
                logFilePath = hevLogFile.absolutePath,
                mtu = mtuResult.mtu
            )
            hevConfigFile.writeText(hevConfigContent)
            VpnLogger.log("Запуск моста tun2socks (FD $fdNum -> 127.0.0.1:$LOCAL_PROXY_PORT, MTU ${mtuResult.mtu})...")

            try {
                org.amnezia.awg.hevtunnel.TProxyService.TProxyStartService(hevConfigFile.absolutePath, fdNum)
                VpnLogger.log("Мост tun2socks успешно запущен.")
                startHevLogMonitor(hevLogFile)
            } catch (e: Throwable) {
                val msg = "Ошибка запуска tun2socks: ${e.message}"
                VpnLogger.log("ОШИБКА: $msg")
                _lastError.value = msg
                stopVpnInternal(stopServiceAfter = true)
                return
            }

            _vpnState.value = ConnectionStatus.CONNECTED
            connectedSinceMs.value = System.currentTimeMillis()
            VlessTileService.requestTileUpdate(applicationContext)
            val modeLabel = if (routingMode.equals("GLOBAL", ignoreCase = true)) "Глобальный" else "По правилам"
            VpnLogger.log("VPN-туннель активен ($coreName)! Режим: $modeLabel.")
            updateNotification("Подключено • ${profile.name} ($modeLabel)")
            startTrafficMonitor(profile.name, modeLabel)
            registerNetworkMonitor(configuredMtu)

        } catch (e: Exception) {
            val msg = "Сбой подключения: ${e.message ?: "неизвестная ошибка"}"
            VpnLogger.log("ОШИБКА: $msg")
            _lastError.value = msg
            stopVpnInternal(stopServiceAfter = true)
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
                if (!ipv4Dns.isNullOrBlank()) {
                    return ipv4Dns
                }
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

    private fun prepareXrayGeoAssets(): File? {
        return try {
            val targetDir = File(filesDir, "xray_assets")
            if (!targetDir.exists()) targetDir.mkdirs()

            val apkStamp = try {
                val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.getPackageInfo(packageName, 0)
                }
                "${BuildConfig.VERSION_CODE}:${pkgInfo.lastUpdateTime}"
            } catch (_: Exception) {
                "${BuildConfig.VERSION_CODE}"
            }
            val stampFile = File(targetDir, ".asset_stamp")
            val isStampFresh = stampFile.exists() && stampFile.readText().trim() == apkStamp

            val assetNames = listOf("geoip.dat", "geosite.dat")
            var extractedAny = false
            for (name in assetNames) {
                val outFile = File(targetDir, name)
                if (!isStampFresh || !outFile.exists() || outFile.length() == 0L) {
                    try {
                        assets.open(name).use { input ->
                            FileOutputStream(outFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                        extractedAny = true
                    } catch (e: Exception) {
                        Log.w(TAG, "Asset $name not found in APK assets: ${e.message}")
                    }
                }
            }
            if (!isStampFresh && extractedAny) {
                stampFile.writeText(apkStamp)
            }
            targetDir
        } catch (e: Exception) {
            Log.w(TAG, "Failed preparing Xray geo assets: ${e.message}")
            null
        }
    }

    private suspend fun waitForLocalProxyReady(proc: Process, port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 150)
                    return true
                }
            } catch (_: Exception) {
                delay(100)
            }
        }
        return false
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
            try {
                builder.addAddress("fd00:1::1", 126)
                builder.addRoute("::", 0)
                VpnLogger.log("Защита от утечки IPv6 активна (маршрут ::/0 замкнут в TUN).")
            } catch (e: Exception) {
                VpnLogger.log("Предупреждение: не удалось настроить IPv6-ловушку в TUN: ${e.message}")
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
                try {
                    builder.addAllowedApplication(pkg)
                    allowedCount++
                    val kind = if (pkg in companionPackages) "зависимость" else "VPN"
                    VpnLogger.log("Per-App ($kind): '$pkg' направлено в туннель")
                } catch (e: Exception) {
                    VpnLogger.log("Предупреждение: не удалось добавить '$pkg' в VPN: ${e.message}")
                }
            }
            if (allowedCount > 0) {
                VpnLogger.log("Режим белого списка приложений: $allowedCount прил. в VPN, остальные в обход.")
            }
        }

        // Always exclude our own package when not in an active allowlist to prevent a TUN self-loop
        if (allowedCount == 0) {
            try {
                builder.addDisallowedApplication(packageName)
            } catch (e: Exception) {
                VpnLogger.log("Предупреждение: не удалось исключить собственный пакет: ${e.message}")
            }

            if (isRuleMode && directAppRules.isNotEmpty()) {
                for (rule in directAppRules) {
                    try {
                        builder.addDisallowedApplication(rule.value)
                        VpnLogger.log("Per-App (Обход): '${rule.value}' исключено из VPN")
                    } catch (e: Exception) {
                        VpnLogger.log("Предупреждение: не удалось исключить '${rule.value}': ${e.message}")
                    }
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
                VpnLogger.log("IP сервера $serverIp исключён из маршрутов TUN.")
            } catch (ex: Exception) {
                Log.w(TAG, "addRouteExcludeAddress unavailable: ${ex.message}")
            }
        }

        vpnInterface = builder.establish()
            ?: throw IllegalStateException("Система отклонила создание TUN-интерфейса (нет разрешения VPN).")
        VpnLogger.log("TUN-интерфейс 'tun0' успешно создан.")
    }

    private fun extractCoreBinary(useXray: Boolean): File? {
        val libName = if (useXray) "libxray.so" else "libsing-box.so"
        val nativeLibFile = File(applicationInfo.nativeLibraryDir, libName)
        if (nativeLibFile.exists()) {
            VpnLogger.log("Найдена библиотека ядра: ${nativeLibFile.name} (${nativeLibFile.length()} байт)")
            return nativeLibFile
        }

        val fallbackName = if (useXray) "bin/xray" else "bin/sing-box"
        val fallbackFile = File(filesDir, fallbackName)
        if (fallbackFile.exists()) {
            try {
                fallbackFile.setExecutable(true, false)
            } catch (_: Exception) {
            }
            VpnLogger.log("Найден резервный файл ядра: ${fallbackFile.absolutePath}")
            return fallbackFile
        }

        VpnLogger.log("ОШИБКА: Файл $libName не найден в ${applicationInfo.nativeLibraryDir}")
        return null
    }

    private fun getCoreVersion(binary: File, useXray: Boolean): String {
        return try {
            val proc = ProcessBuilder(binary.absolutePath, "version").start()
            val versionStr = proc.inputStream.bufferedReader().use { it.readLine()?.trim() } ?: "Неизвестно"
            proc.destroy()
            versionStr
        } catch (_: Exception) {
            if (useXray) "Xray-core" else "sing-box"
        }
    }

    private fun executeCoreProcess(
        binary: File,
        config: File,
        coreName: String,
        xrayAssetDir: File?
    ) {
        try {
            coreProcess?.destroy()
            logReaderJob?.cancel()

            if (binary.absolutePath.contains("files/bin")) {
                try {
                    binary.setExecutable(true, false)
                    Runtime.getRuntime().exec(arrayOf("chmod", "755", binary.absolutePath)).waitFor()
                } catch (e: Exception) {
                    Log.w(TAG, "chmod failed: ${e.message}")
                }
                if (!binary.canExecute()) {
                    VpnLogger.log("ОШИБКА: Нет прав на выполнение ${binary.absolutePath}")
                    return
                }
            }

            val pb = ProcessBuilder(
                binary.absolutePath,
                "run",
                "-c",
                config.absolutePath
            ).redirectErrorStream(true)

            if (xrayAssetDir != null) {
                pb.environment()["XRAY_LOCATION_ASSET"] = xrayAssetDir.absolutePath
            }

            val proc = pb.start()
            coreProcess = proc

            val pidVal = try {
                val method = proc.javaClass.getMethod("getPid")
                method.invoke(proc) as? Int ?: -1
            } catch (_: Exception) {
                try {
                    val field = proc.javaClass.getDeclaredField("pid")
                    field.isAccessible = true
                    field.getInt(proc)
                } catch (_: Exception) {
                    -1
                }
            }
            singBoxPid.value = pidVal
            VpnLogger.log("Процесс $coreName запущен (PID $pidVal)")

            logReaderJob = serviceScope.launch {
                try {
                    proc.inputStream.bufferedReader().use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val cleanLine = stripAnsiCodes(line ?: "")
                            if (cleanLine.isNotEmpty()) {
                                VpnLogger.log("[Core] $cleanLine")
                                singBoxLastOutput.value = cleanLine
                                singBoxOutputLog.update { current ->
                                    (current + cleanLine).takeLast(80)
                                }
                                TunnelHealthClassifier.classifyLogLine(cleanLine)?.let { warning ->
                                    _tunnelHealthWarning.value = warning
                                }
                            }
                        }
                    }
                    val exitCode = proc.waitFor()
                    VpnLogger.log("[Core] $coreName завершился с кодом $exitCode")
                    if (!isIntentionalStop && _vpnState.value != ConnectionStatus.DISCONNECTED) {
                        val tail = singBoxLastOutput.value
                        val msg = if (tail.isNotEmpty()) {
                            "Ядро $coreName завершилось с ошибкой (код $exitCode): $tail"
                        } else {
                            "Ядро $coreName аварийно завершилось (код $exitCode)."
                        }
                        VpnLogger.log("ОШИБКА: $msg")
                        _lastError.value = msg
                        serviceScope.launch {
                            serviceMutex.withLock {
                                stopVpnInternal(stopServiceAfter = true)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "Log reader finished: ${e.message}")
                }
            }
        } catch (e: Exception) {
            VpnLogger.log("ОШИБКА запуска $coreName: ${e.message}")
        }
    }

    private fun stopVpnInternal(stopServiceAfter: Boolean) {
        if (_vpnState.value == ConnectionStatus.DISCONNECTED && coreProcess == null && vpnInterface == null) {
            if (stopServiceAfter) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }

        isIntentionalStop = true
        _vpnState.value = ConnectionStatus.DISCONNECTING
        VlessTileService.requestTileUpdate(applicationContext)
        VpnLogger.log("Отключение VPN-туннеля...")

        trafficMonitorJob?.cancel()
        trafficMonitorJob = null
        unregisterNetworkMonitor()
        rxSpeedBytesPerSec.value = 0L
        txSpeedBytesPerSec.value = 0L
        sessionRxBytes.value = 0L
        sessionTxBytes.value = 0L
        connectedSinceMs.value = null

        logReaderJob?.cancel()
        logReaderJob = null
        hevLogReaderJob?.cancel()
        hevLogReaderJob = null

        try {
            org.amnezia.awg.hevtunnel.TProxyService.TProxyStopService()
            VpnLogger.log("Мост tun2socks остановлен.")
        } catch (e: Throwable) {
            Log.d(TAG, "Stop TProxyService: ${e.message}")
        }

        destroyCoreProcessSafely()

        try {
            vpnInterface?.close()
            vpnInterface = null
        } catch (e: Exception) {
            Log.w(TAG, "Error closing TUN interface: ${e.message}")
        }

        lastGeneratedConfig.value = ""
        singBoxPid.value = -1
        singBoxLastOutput.value = ""
        singBoxOutputLog.value = emptyList()
        singBoxVersion.value = "Неизвестно"
        tunFd.value = -1

        _activeProfile.value = null
        _tunnelHealthWarning.value = null
        _vpnState.value = ConnectionStatus.DISCONNECTED
        VlessTileService.requestTileUpdate(applicationContext)
        VpnLogger.log("VPN успешно отключён.")

        if (stopServiceAfter) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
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
                    if (baselineRx >= 0L) {
                        sessionRxBytes.value = (curRxRaw - baselineRx).coerceAtLeast(0L)
                    } else {
                        sessionRxBytes.update { it + deltaRx }
                    }
                    if (baselineTx >= 0L) {
                        sessionTxBytes.value = (curTxRaw - baselineTx).coerceAtLeast(0L)
                    } else {
                        sessionTxBytes.update { it + deltaTx }
                    }
                    lastRx = curRxRaw
                    lastTx = curTxRaw

                    tick++
                    if (tick % 3 == 0) {
                        val rxStr = TrafficFormatter.formatSpeed(deltaRx)
                        val txStr = TrafficFormatter.formatSpeed(deltaTx)
                        updateNotification("$profileName ($modeLabel) • ↓ $rxStr ↑ $txStr")
                    }
                }
            }
        }
    }

    override fun onRevoke() {
        VpnLogger.log("Системное разрешение VPN отозвано.")
        serviceScope.launch {
            serviceMutex.withLock {
                stopVpnInternal(stopServiceAfter = true)
            }
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        isIntentionalStop = true
        unregisterNetworkMonitor()
        trafficMonitorJob?.cancel()
        trafficMonitorJob = null
        hevLogReaderJob?.cancel()
        hevLogReaderJob = null
        rxSpeedBytesPerSec.value = 0L
        txSpeedBytesPerSec.value = 0L
        sessionRxBytes.value = 0L
        sessionTxBytes.value = 0L
        connectedSinceMs.value = null
        try {
            org.amnezia.awg.hevtunnel.TProxyService.TProxyStopService()
        } catch (_: Throwable) {
        }
        destroyCoreProcessSafely()
        try {
            vpnInterface?.close()
            vpnInterface = null
        } catch (_: Exception) {
        }
        _activeProfile.value = null
        _tunnelHealthWarning.value = null
        _vpnState.value = ConnectionStatus.DISCONNECTED
        VlessTileService.requestTileUpdate(applicationContext)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(serviceChannel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            notificationIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, VlessVpnService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pendingIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.vpn_action_disconnect),
                stopPendingIntent
            )
            .setOngoing(true)
            .build()
    }

    private fun destroyCoreProcessSafely() {
        val proc = coreProcess ?: return
        coreProcess = null
        try {
            proc.destroy()
            val exited = proc.waitFor(350, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!exited && proc.isAlive) {
                proc.destroyForcibly()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error destroying core process: ${e.message}")
            try {
                if (proc.isAlive) proc.destroyForcibly()
            } catch (_: Exception) {
            }
        }
    }

    private fun startHevLogMonitor(logFile: File) {
        hevLogReaderJob?.cancel()
        hevLogReaderJob = serviceScope.launch {
            var reportedLines = 0
            while (_vpnState.value == ConnectionStatus.CONNECTED || _vpnState.value == ConnectionStatus.CONNECTING) {
                try {
                    if (logFile.exists()) {
                        val lines = logFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }
                        if (lines.size > reportedLines) {
                            val newLines = lines.subList(reportedLines, lines.size)
                            for (line in newLines) {
                                val entry = "[HevTunnel] $line"
                                VpnLogger.log(entry)
                                singBoxOutputLog.update { current ->
                                    (current + entry).takeLast(80)
                                }
                            }
                            reportedLines = lines.size
                        }
                    }
                } catch (_: Exception) {
                }
                delay(1500L)
            }
        }
    }

    private fun registerNetworkMonitor(configuredMtu: Int) {
        unregisterNetworkMonitor()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                val detected = MtuDetector.detect(applicationContext, configuredMtu)
                if (configuredMtu == MtuDetector.AUTO_MTU && detected.mtu != activeMtu.value) {
                    VpnLogger.log(
                        "Смена сети (${detected.transportLabel}): рекомендуемый MTU ${detected.mtu} (текущий TUN: ${activeMtu.value})."
                    )
                }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (e: Exception) {
            Log.d(TAG, "Unable to register network monitor: ${e.message}")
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

    private fun updateNotification(text: String) {
        val notification = buildNotification(text)
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, notification)
    }
}
