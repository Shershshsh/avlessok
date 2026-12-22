package com.example

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppDatabase
import com.example.data.RoutingRuleRepository
import com.example.data.SubscriptionRepository
import com.example.data.VlessPreferencesRepository
import com.example.data.VlessProfileRepository
import com.example.log.VpnLogger
import com.example.parser.VlessUrlParser
import com.example.telemetry.AppTelemetry
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ProfilesScreen
import com.example.ui.screens.RulesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.VpnViewModel
import com.example.vpn.VlessTileService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.PrintWriter
import java.io.StringWriter

private enum class AppTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    DASHBOARD("dashboard", R.string.nav_dashboard, Icons.Filled.Home, Icons.Outlined.Home, "nav_dashboard"),
    PROFILES("profiles", R.string.nav_profiles, Icons.Filled.Lock, Icons.Outlined.Lock, "nav_profiles"),
    RULES("apps", R.string.nav_rules, Icons.Filled.Apps, Icons.Outlined.Apps, "nav_rules"),
    SETTINGS("settings", R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings, "nav_settings")
}

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: VpnViewModel

    companion object {
        var initException: Throwable? = null
    }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            VpnLogger.logAction("VPN", "Системное разрешение VPN получено")
            AppTelemetry.trackEvent("vpn_permission_result", mapOf("granted" to true))
            val active = viewModel.selectedProfile.value
            if (active != null) {
                viewModel.startVpnServiceDirectly(this, active.id)
            }
        } else {
            VpnLogger.logAction("VPN", "Пользователь отклонил системное разрешение VPN")
            AppTelemetry.trackEvent("vpn_permission_result", mapOf("granted" to false))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VpnLogger.init(applicationContext)
        enableEdgeToEdge()

        try {
            val database = AppDatabase.getDatabase(applicationContext)
            val profileRepo = VlessProfileRepository(database.profileDao())
            val routingRepo = RoutingRuleRepository(database.routingRuleDao())
            val preferencesRepo = VlessPreferencesRepository(applicationContext)
            val subscriptionRepo = SubscriptionRepository(database.subscriptionDao())

            viewModel = ViewModelProvider(
                this,
                VpnViewModel.Factory(application, profileRepo, routingRepo, preferencesRepo, subscriptionRepo)
            )[VpnViewModel::class.java]

            dispatchDeepLinkIfPresent(intent)
        } catch (e: Throwable) {
            initException = e
            VpnLogger.logError("Инициализация", "MainActivity.onCreate", e)
            AppTelemetry.trackError("main_activity_init_failed", "Critical initialization failed", e)
            android.util.Log.e("MainActivity", "Critical initialization failed", e)
        }

        setContent {
            MyApplicationTheme {
                val dbgPrefs = remember { getSharedPreferences(VlessokApplication.PREFS_NAME, Context.MODE_PRIVATE) }
                var showCrashTrace by remember { mutableStateOf(dbgPrefs.getString(VlessokApplication.KEY_LAST_CRASH_TRACE, null)) }

                when {
                    showCrashTrace != null -> {
                        val safeTrace = showCrashTrace ?: ""
                        CrashDiagnosticsScreen(
                            trace = safeTrace,
                            onCopy = {
                                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("vlessok_crash", VpnLogger.redactSecrets(safeTrace)))
                            },
                            onShare = {
                                val shareIntent = runCatching {
                                    VpnLogger.createShareLogIntent(
                                        this@MainActivity,
                                        listOf("Crash Stack Trace" to safeTrace)
                                    )
                                }.getOrNull()
                                if (shareIntent != null) {
                                    runCatching {
                                        startActivity(Intent.createChooser(shareIntent, "Отправить отчёт о сбое"))
                                    }
                                }
                            },
                            onRetry = {
                                dbgPrefs.edit().remove(VlessokApplication.KEY_LAST_CRASH_TRACE).apply()
                                showCrashTrace = null
                                recreate()
                            }
                        )
                    }
                    !::viewModel.isInitialized -> {
                        InitFailureFallbackScreen(initException)
                    }
                    else -> {
                        MainAppShell(
                            viewModel = viewModel,
                            onRequestVpnPermission = {
                                val prepareIntent = VpnService.prepare(this@MainActivity)
                                if (prepareIntent != null) {
                                    vpnPermissionLauncher.launch(prepareIntent)
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchDeepLinkIfPresent(intent)
    }

    private fun dispatchDeepLinkIfPresent(intent: Intent?) {
        if (!::viewModel.isInitialized) return
        if (intent?.action == Intent.ACTION_VIEW) {
            val dataString = intent.dataString
            if (!dataString.isNullOrBlank()) {
                viewModel.handleIncomingDeepLink(dataString)
                intent.data = null
            }
        }
    }
}

@Composable
private fun MainAppShell(
    viewModel: VpnViewModel,
    onRequestVpnPermission: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var currentTab by rememberSaveable { mutableStateOf(AppTab.DASHBOARD) }
    var expandDiagnosticsInSettings by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val navigateToTab: (AppTab) -> Unit = { target ->
        if (currentTab != target) {
            currentTab = target
            VpnLogger.logAction("Навигация", "Вкладка: ${target.route}")
            AppTelemetry.trackScreen(target.route)
        }
    }

    LaunchedEffect(Unit) {
        AppTelemetry.trackScreen(currentTab.route)
    }

    val navigateToDiagnostics: () -> Unit = {
        expandDiagnosticsInSettings = true
        navigateToTab(AppTab.SETTINGS)
    }

    val hasNotificationPermission = remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasPromptedNotifications by remember { mutableStateOf(false) }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission.value = granted
        if (!granted) {
            VpnLogger.log("Уведомления отклонены — VPN продолжит работу без индикатора в шторке.")
        }
        viewModel.toggleVpnConnection(context)
    }

    val settingsNotificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission.value = granted
        VpnLogger.logAction("Настройки", "Разрешение уведомлений: ${if (granted) "выдано" else "отклонено"}")
        scope.launch {
            snackbarHostState.showSnackbar(
                if (granted) "Уведомления о статусе VPN включены."
                else "Уведомления отклонены. Их можно включить в системных настройках."
            )
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationPermission.value =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val onConnectClick: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasNotificationPermission.value &&
            !hasPromptedNotifications
        ) {
            hasPromptedNotifications = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.toggleVpnConnection(context)
        }
    }

    val onRequestNotificationsFromSettings: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                hasNotificationPermission.value = true
            } else {
                settingsNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val onOpenAppSettingsScreen: () -> Unit = {
        VpnLogger.logAction("Настройки", "Открыты системные настройки приложения")
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        runCatching { context.startActivity(intent) }
    }

    val onOpenVpnSystemSettings: () -> Unit = {
        VpnLogger.logAction("Настройки", "Открыты системные настройки VPN Android")
        try {
            context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
        } catch (_: Exception) {
            scope.launch { snackbarHostState.showSnackbar("Откройте «Настройки Android → Сеть и интернет → VPN».") }
        }
    }

    var showManualTileGuide by remember { mutableStateOf(false) }
    val onRequestPinQuickTile: () -> Unit = {
        VpnLogger.logAction("Настройки", "Запрошено добавление плитки в шторку")
        val launched = VlessTileService.requestPinTile(context) { message ->
            scope.launch { snackbarHostState.showSnackbar(message) }
        }
        if (!launched) {
            showManualTileGuide = true
        }
    }

    val onShowMessage: (String) -> Unit = { msg ->
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    val onCopyDiagnostics: () -> Unit = {
        val text = viewModel.buildRedactedDiagnosticsText()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("vlessok_diagnostics", text))
        onShowMessage("Диагностика скопирована (ключи скрыты)")
    }

    val onShareDiagnostics: () -> Unit = {
        val shareIntent = viewModel.createShareDiagnosticsIntent(context)
        if (shareIntent != null) {
            try {
                context.startActivity(Intent.createChooser(shareIntent, "Отправить отчёт vlessok"))
            } catch (_: Exception) {
                onShowMessage("Не найдено приложение для отправки отчёта.")
            }
        } else {
            onShowMessage("Не удалось подготовить файл отчёта.")
        }
    }

    val onOpenUpdateUrl: (String) -> Unit = { url ->
        try {
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(viewIntent)
        } catch (_: Exception) {
            onShowMessage("Не найден браузер для скачивания обновления.")
        }
    }

    val pendingDeepLink by viewModel.pendingDeepLinkUri.collectAsStateWithLifecycle()
    LaunchedEffect(pendingDeepLink) {
        if (pendingDeepLink != null) {
            currentTab = AppTab.PROFILES
        }
    }

    if (pendingDeepLink != null) {
        val preview = remember(pendingDeepLink) {
            VlessUrlParser.parseWithResult(pendingDeepLink ?: "")
        }
        AlertDialog(
            onDismissRequest = { viewModel.dismissPendingDeepLink() },
            title = { Text("Импорт профиля по ссылке") },
            text = {
                when (preview) {
                    is VlessUrlParser.ParseResult.Success -> {
                        val p = preview.profile
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Добавить этот сервер в список профилей?", fontSize = 13.sp)
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(p.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text(
                                        text = "${p.protocolBadge} • ${p.server}:${p.port} • ${p.coreEngineLabel}",
                                        fontSize = 12.sp,
                                        fontFamily = MonoFontFamily,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    is VlessUrlParser.ParseResult.Error -> {
                        Text(preview.message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                if (preview is VlessUrlParser.ParseResult.Success) {
                    Button(
                        onClick = { viewModel.confirmImportPendingDeepLink() },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("confirm_deeplink_import_button")
                    ) {
                        Text("Импортировать")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissPendingDeepLink() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Отмена")
                }
            }
        )
    }

    if (showManualTileGuide) {
        AlertDialog(
            onDismissRequest = { showManualTileGuide = false },
            title = { Text("Добавление плитки в шторку") },
            text = {
                Text(
                    "На вашей версии Android плитку нужно закрепить вручную:\n1. Дважды свайпните вниз от верхнего края экрана.\n2. Нажмите значок карандаша (редактировать).\n3. Перетащите плитку «vlessok VPN» вверх в активную область.",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = { showManualTileGuide = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Понятно")
                }
            }
        )
    }

    // Return to Dashboard on system Back when viewing secondary tabs
    BackHandler(enabled = currentTab != AppTab.DASHBOARD) {
        navigateToTab(AppTab.DASHBOARD)
    }

    LaunchedEffect(Unit) {
        viewModel.uiEvent.collectLatest { event ->
            when (event) {
                is VpnViewModel.UiEvent.RequestVpnPermission -> onRequestVpnPermission()
                is VpnViewModel.UiEvent.ShowSnackbar -> {
                    snackbarHostState.showSnackbar(event.message)
                }
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWideScreen = maxWidth >= 600.dp

        if (isWideScreen) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
                ) {
                    Spacer(modifier = Modifier.height(12.dp))
                    AppTab.entries.forEach { tab ->
                        val selected = currentTab == tab
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navigateToTab(tab) },
                            icon = {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = stringResource(tab.labelRes)
                                )
                            },
                            label = { Text(stringResource(tab.labelRes)) },
                            colors = NavigationRailItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier.testTag(tab.testTag)
                        )
                    }
                }

                Scaffold(
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End),
                    modifier = Modifier.weight(1f)
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        TabContent(
                            currentTab = currentTab,
                            viewModel = viewModel,
                            onNavigateToProfiles = { navigateToTab(AppTab.PROFILES) },
                            onNavigateToRules = { navigateToTab(AppTab.RULES) },
                            onNavigateToDiagnostics = navigateToDiagnostics,
                            onToggleConnection = onConnectClick,
                            onShowMessage = onShowMessage,
                            onCopyDiagnostics = onCopyDiagnostics,
                            onShareDiagnostics = onShareDiagnostics,
                            initialExpandDiagnostics = expandDiagnosticsInSettings,
                            onDiagnosticsExpandConsumed = { expandDiagnosticsInSettings = false },
                            notificationsGranted = hasNotificationPermission.value,
                            onRequestNotifications = onRequestNotificationsFromSettings,
                            onOpenAppSettings = onOpenAppSettingsScreen,
                            onRequestPinQuickTile = onRequestPinQuickTile,
                            onOpenVpnSettings = onOpenVpnSystemSettings,
                            onOpenUpdateUrl = onOpenUpdateUrl,
                            modifier = Modifier.widthIn(max = 680.dp)
                        )
                    }
                }
            }
        } else {
            Scaffold(
                bottomBar = {
                    Column {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
                        )
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets.navigationBars
                        ) {
                            AppTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateToTab(tab) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = stringResource(tab.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(tab.labelRes), maxLines = 1) },
                                    colors = NavigationBarItemDefaults.colors(
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }
                },
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                contentWindowInsets = WindowInsets.safeDrawing,
                modifier = Modifier.fillMaxSize()
            ) { innerPadding ->
                TabContent(
                    currentTab = currentTab,
                    viewModel = viewModel,
                    onNavigateToProfiles = { navigateToTab(AppTab.PROFILES) },
                    onNavigateToRules = { navigateToTab(AppTab.RULES) },
                    onNavigateToDiagnostics = navigateToDiagnostics,
                    onToggleConnection = onConnectClick,
                    onShowMessage = onShowMessage,
                    onCopyDiagnostics = onCopyDiagnostics,
                    onShareDiagnostics = onShareDiagnostics,
                    initialExpandDiagnostics = expandDiagnosticsInSettings,
                    onDiagnosticsExpandConsumed = { expandDiagnosticsInSettings = false },
                    notificationsGranted = hasNotificationPermission.value,
                    onRequestNotifications = onRequestNotificationsFromSettings,
                    onOpenAppSettings = onOpenAppSettingsScreen,
                    onRequestPinQuickTile = onRequestPinQuickTile,
                    onOpenVpnSettings = onOpenVpnSystemSettings,
                    onOpenUpdateUrl = onOpenUpdateUrl,
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }
}

@Composable
private fun TabContent(
    currentTab: AppTab,
    viewModel: VpnViewModel,
    onNavigateToProfiles: () -> Unit,
    onNavigateToRules: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onToggleConnection: () -> Unit,
    onShowMessage: (String) -> Unit,
    onCopyDiagnostics: () -> Unit,
    onShareDiagnostics: () -> Unit,
    initialExpandDiagnostics: Boolean,
    onDiagnosticsExpandConsumed: () -> Unit,
    notificationsGranted: Boolean,
    onRequestNotifications: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestPinQuickTile: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onOpenUpdateUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    when (currentTab) {
        AppTab.DASHBOARD -> DashboardScreen(
            viewModel = viewModel,
            onNavigateToProfiles = onNavigateToProfiles,
            onNavigateToRules = onNavigateToRules,
            onNavigateToDiagnostics = onNavigateToDiagnostics,
            onToggleConnection = onToggleConnection,
            onOpenUpdateUrl = onOpenUpdateUrl,
            modifier = modifier
        )
        AppTab.PROFILES -> ProfilesScreen(
            viewModel = viewModel,
            onShowMessage = onShowMessage,
            modifier = modifier
        )
        AppTab.RULES -> RulesScreen(
            viewModel = viewModel,
            modifier = modifier
        )
        AppTab.SETTINGS -> SettingsScreen(
            viewModel = viewModel,
            notificationsGranted = notificationsGranted,
            initialExpandDiagnostics = initialExpandDiagnostics,
            onDiagnosticsExpandConsumed = onDiagnosticsExpandConsumed,
            onRequestNotifications = onRequestNotifications,
            onOpenAppSettings = onOpenAppSettings,
            onRequestPinQuickTile = onRequestPinQuickTile,
            onOpenVpnSettings = onOpenVpnSettings,
            onCopyDiagnostics = onCopyDiagnostics,
            onShareDiagnostics = onShareDiagnostics,
            onOpenUpdateUrl = onOpenUpdateUrl,
            modifier = modifier
        )
    }
}

@Composable
private fun CrashDiagnosticsScreen(
    trace: String,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onRetry: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Диагностика сбоя vlessok",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onErrorContainer,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Приложение восстановилось после критической ошибки. Вы можете отправить отчёт разработчику (ключи скрыты автоматически):",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.small
                    )
                    .padding(10.dp)
            ) {
                item {
                    Text(
                        text = trace,
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onShare,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("share_crash_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Отправить отчёт", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onCopy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("copy_crash_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Копировать", fontSize = 13.sp)
                }
            }
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("retry_crash_button")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Очистить и запустить заново", fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun InitFailureFallbackScreen(exception: Throwable?) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Ошибка инициализации",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(64.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Ошибка инициализации",
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Не удалось инициализировать локальную базу данных или хранилище ключей.",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                if (exception != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    val sw = StringWriter()
                    exception.printStackTrace(PrintWriter(sw))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .background(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.small
                            )
                            .padding(8.dp)
                    ) {
                        item {
                            Text(
                                text = sw.toString(),
                                fontSize = 11.sp,
                                fontFamily = MonoFontFamily,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }
}
