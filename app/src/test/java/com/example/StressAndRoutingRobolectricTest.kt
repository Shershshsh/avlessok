package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.config.SingBoxConfigGenerator
import com.example.config.XrayConfigGenerator
import com.example.data.AppDatabase
import com.example.data.RoutingRule
import com.example.data.RoutingRuleRepository
import com.example.data.Subscription
import com.example.data.SubscriptionRepository
import com.example.data.VlessPreferencesRepository
import com.example.data.VlessProfile
import com.example.data.VlessProfileRepository
import com.example.network.MtuDetector
import com.example.parser.VlessUrlParser
import com.example.ui.screens.EditProfileDialog
import com.example.ui.screens.RulesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.VpnViewModel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StressAndRoutingRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var database: AppDatabase
    private lateinit var profileRepo: VlessProfileRepository
    private lateinit var ruleRepo: RoutingRuleRepository
    private lateinit var prefsRepo: VlessPreferencesRepository
    private lateinit var subRepo: SubscriptionRepository
    private lateinit var viewModel: VpnViewModel

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        profileRepo = VlessProfileRepository(database.profileDao())
        ruleRepo = RoutingRuleRepository(database.routingRuleDao())
        prefsRepo = VlessPreferencesRepository(app)
        subRepo = SubscriptionRepository(database.subscriptionDao())
        viewModel = VpnViewModel(app, profileRepo, ruleRepo, prefsRepo, subRepo)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun awaitCondition(timeoutMs: Long = 3000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", condition())
    }

    @Test
    fun configMatrixStressTest_allTransportsSecuritiesModesAndPerAppRouting() {
        val transports = listOf("tcp", "xhttp", "splithttp", "ws", "grpc", "httpupgrade")
        val securities = listOf("reality", "tls", "none")
        val modes = listOf("GLOBAL", "RULE")

        val appRules = listOf(
            RoutingRule(id = 1, type = RoutingRule.TYPE_PROCESS, value = "com.google.android.apps.bard", action = RoutingRule.ACTION_PROXY),
            RoutingRule(id = 2, type = RoutingRule.TYPE_PROCESS, value = "org.telegram.messenger", action = RoutingRule.ACTION_PROXY)
        )

        var totalConfigsChecked = 0
        for (transport in transports) {
            for (security in securities) {
                for (mode in modes) {
                    for (effectivePerApp in listOf(false, true)) {
                        for (blockIpv6 in listOf(true, false)) {
                            val profile = VlessProfile.createSecure(
                                name = "Node-$transport-$security",
                                server = if (security == "none") "192.168.100.10" else "vpn.example.com",
                                port = 443,
                                uuidStr = "12345678-1234-1234-1234-123456789abc",
                                type = transport,
                                security = security,
                                sni = if (security != "none") "dl.google.com" else "",
                                pbkStr = if (security == "reality") "dGVzdC1wdWJsaWMta2V5LTMyLWJ5dGVzLTAxMjM0NTY" else "",
                                sid = if (security == "reality") "1a2b3c4d" else "",
                                fp = "chrome",
                                path = "/testpath",
                                host = "cdn.example.com",
                                serviceName = "grpc-svc",
                                xhttpMode = "stream-up",
                                flow = if (transport == "tcp" && security != "none") "xtls-rprx-vision" else "",
                                extra = if (transport == "xhttp") "{\"noGRPCHeader\":true}" else "invalid-json-ignored"
                            )

                            val expectedOutbound = if (mode == "GLOBAL" || effectivePerApp) "proxy" else "direct"

                            if (transport == "xhttp" || transport == "splithttp") {
                                val json = JSONObject(
                                    XrayConfigGenerator.generate(
                                        profile = profile,
                                        routingMode = mode,
                                        rules = appRules,
                                        dnsLeakProtection = true,
                                        blockIpv6 = blockIpv6,
                                        serverIp = "203.0.113.10",
                                        hasGeoAssets = false,
                                        effectivePerAppProxy = effectivePerApp
                                    )
                                )
                                assertTrue(json.has("dns"))
                                assertTrue(json.has("inbounds"))
                                assertTrue(json.has("outbounds"))
                                assertTrue(json.has("routing"))

                                val routingRules = json.getJSONObject("routing").getJSONArray("rules")
                                val lastRule = routingRules.getJSONObject(routingRules.length() - 1)
                                assertEquals(expectedOutbound, lastRule.getString("outboundTag"))
                                assertEquals(
                                    expectedOutbound,
                                    json.getJSONArray("outbounds").getJSONObject(0).getString("tag")
                                )

                                val dumpDir = System.getProperty("vlessok.dumpConfigsDir") ?: System.getenv("VLESSOK_DUMP_CONFIGS_DIR")
                                if (!dumpDir.isNullOrBlank()) {
                                    val dir = java.io.File(dumpDir, "xray").apply { mkdirs() }
                                    java.io.File(dir, "xray_${transport}_${security}_${mode}_perapp${effectivePerApp}_ipv6${blockIpv6}.json")
                                        .writeText(json.toString(2))
                                }
                            } else {
                                val json = JSONObject(
                                    SingBoxConfigGenerator.generate(
                                        profile = profile,
                                        routingMode = mode,
                                        rules = appRules,
                                        dnsLeakProtection = true,
                                        blockIpv6 = blockIpv6,
                                        serverIp = "203.0.113.10",
                                        effectivePerAppProxy = effectivePerApp
                                    )
                                )
                                assertTrue(json.has("dns"))
                                assertTrue(json.has("inbounds"))
                                assertTrue(json.has("outbounds"))
                                assertTrue(json.has("route"))

                                val route = json.getJSONObject("route")
                                assertFalse("Pure Per-App sing-box must never emit remote rule_set", route.has("rule_set"))
                                assertEquals(expectedOutbound, route.getString("final"))
                                assertEquals(
                                    if (expectedOutbound == "proxy") "remote-dns" else "local-dns",
                                    json.getJSONObject("dns").getString("final")
                                )

                                val dumpDir = System.getProperty("vlessok.dumpConfigsDir") ?: System.getenv("VLESSOK_DUMP_CONFIGS_DIR")
                                if (!dumpDir.isNullOrBlank()) {
                                    val dir = java.io.File(dumpDir, "singbox").apply { mkdirs() }
                                    java.io.File(dir, "sb_${transport}_${security}_${mode}_perapp${effectivePerApp}_ipv6${blockIpv6}.json")
                                        .writeText(json.toString(2))
                                }
                            }
                            totalConfigsChecked++
                        }
                    }
                }
            }
        }
        assertEquals(transports.size * securities.size * modes.size * 4, totalConfigsChecked)

        // Hysteria 2 sing-box matrix (single port, port hopping mport, Salamander obfs, bandwidth caps, GLOBAL & RULE)
        val hy2Variants = listOf(
            "plain" to VlessProfile.createSecure(
                name = "HY2-Plain",
                server = "hy2.example.com",
                port = 443,
                uuidStr = "myHy2Pass123",
                protocol = VlessProfile.PROTOCOL_HYSTERIA2,
                type = "quic",
                security = "tls",
                sni = "hy2.example.com"
            ),
            "mport_salamander" to VlessProfile.createSecure(
                name = "HY2-Full",
                server = "hy2.example.com",
                port = 443,
                uuidStr = "myHy2Pass456",
                protocol = VlessProfile.PROTOCOL_HYSTERIA2,
                type = "quic",
                security = "tls",
                sni = "cdn.example.com",
                alpn = "h3",
                allowInsecure = true,
                obfsType = "salamander",
                obfsPasswordStr = "salKey99",
                upMbps = 100,
                downMbps = 500,
                mport = "20000-50000"
            )
        )
        for ((variantName, hy2Profile) in hy2Variants) {
            for (mode in modes) {
                val json = JSONObject(
                    SingBoxConfigGenerator.generate(
                        profile = hy2Profile,
                        routingMode = mode,
                        rules = appRules,
                        dnsLeakProtection = true,
                        blockIpv6 = true,
                        serverIp = "203.0.113.55",
                        effectivePerAppProxy = true
                    )
                )
                val outbounds = json.getJSONArray("outbounds")
                val proxyOut = outbounds.getJSONObject(0)
                assertEquals("hysteria2", proxyOut.getString("type"))
                assertEquals(hy2Profile.password, proxyOut.getString("password"))
                // Hysteria 2 QUIC TLS must NOT contain uTLS
                assertFalse(proxyOut.getJSONObject("tls").has("utls"))
                if (variantName == "mport_salamander") {
                    assertFalse("server_port must not coexist with server_ports", proxyOut.has("server_port"))
                    assertEquals("20000:50000", proxyOut.getJSONArray("server_ports").getString(0))
                    assertEquals("30s", proxyOut.getString("hop_interval"))
                    assertEquals("salamander", proxyOut.getJSONObject("obfs").getString("type"))
                    assertEquals("salKey99", proxyOut.getJSONObject("obfs").getString("password"))
                    assertEquals(100, proxyOut.getInt("up_mbps"))
                    assertEquals(500, proxyOut.getInt("down_mbps"))
                } else {
                    assertEquals(443, proxyOut.getInt("server_port"))
                    assertFalse(proxyOut.has("server_ports"))
                }

                val dumpDir = System.getProperty("vlessok.dumpConfigsDir") ?: System.getenv("VLESSOK_DUMP_CONFIGS_DIR")
                if (!dumpDir.isNullOrBlank()) {
                    val dir = java.io.File(dumpDir, "singbox").apply { mkdirs() }
                    java.io.File(dir, "sb_hy2_${variantName}_${mode}.json")
                        .writeText(json.toString(2))
                }
            }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun settingsScreen_omitsRedundantTogglesAndHostsUnifiedDiagnostics() {
        viewModel.setRoutingMode("GLOBAL")
        viewModel.toggleAutoConnectOnBoot(true)
        awaitCondition {
            viewModel.routingMode.value == "GLOBAL" && viewModel.autoConnectOnBootEnabled.value
        }

        var shared = false
        var copied = false
        composeTestRule.setContent {
            MyApplicationTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onShareDiagnostics = { shared = true },
                    onCopyDiagnostics = { copied = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Manual MTU, IPv6, DNS leak, and duplicate mode switcher are all removed
        composeTestRule.onNodeWithTag("mtu_option_1380").assertDoesNotExist()
        composeTestRule.onNodeWithTag("mtu_option_auto").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_mode_rule").assertDoesNotExist()
        composeTestRule.onNodeWithTag("switch_dns_leak").assertDoesNotExist()
        composeTestRule.onNodeWithTag("switch_block_ipv6").assertDoesNotExist()

        // Unified collapsible live log feed lives inside Settings
        composeTestRule.onNodeWithTag("diagnostics_log_toggle").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_live_log_feed").performScrollTo().assertIsDisplayed()

        // Diagnostics share & copy actions work
        composeTestRule.onNodeWithTag("share_diagnostics_button").performScrollTo().performClick()
        assertTrue(shared)
        composeTestRule.onNodeWithTag("copy_diagnostics_button").performScrollTo().performClick()
        assertTrue(copied)

        // Minimal version footer omits technical boilerplate
        composeTestRule.onNodeWithTag("app_version_footer").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Keystore", substring = true).assertDoesNotExist()

        // Reset settings dialog restores defaults cleanly
        composeTestRule.onNodeWithTag("reset_settings_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("confirm_reset_settings_button").performClick()
        awaitCondition {
            viewModel.routingMode.value == "RULE" && !viewModel.autoConnectOnBootEnabled.value
        }
        assertEquals("RULE", viewModel.routingMode.value)
        assertFalse(viewModel.autoConnectOnBootEnabled.value)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun rulesScreen_showsGlobalModeWarningAndTogglesPerAppRows() {
        viewModel.setRoutingMode("GLOBAL")
        awaitCondition { viewModel.routingMode.value == "GLOBAL" }

        runBlocking {
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_PROCESS, "com.google.android.apps.bard", RoutingRule.ACTION_PROXY)
        }

        composeTestRule.setContent {
            MyApplicationTheme {
                RulesScreen(viewModel = viewModel)
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 3000) {
            viewModel.routingRules.value.size == 1
        }
        composeTestRule.waitForIdle()

        // GLOBAL mode warning banner is shown and quick-switch button switches to RULE ("Приложения")
        composeTestRule.onNodeWithTag("global_mode_rules_warning").assertIsDisplayed()
        composeTestRule.onNodeWithTag("switch_to_rule_mode_button").assertHeightIsAtLeast(48.dp).performClick()
        awaitCondition { viewModel.routingMode.value == "RULE" }

        // Preset strip & Gemini app row with companion badge are visible
        composeTestRule.onNodeWithTag("app_presets_row").assertIsDisplayed()
        composeTestRule.onNodeWithTag("app_row_com.google.android.apps.bard").assertIsDisplayed()
        composeTestRule.onNodeWithTag("app_switch_com.google.android.apps.bard").performClick()
        awaitCondition { viewModel.routingRules.value.isEmpty() }
    }

    @Test
    fun geminiPreset_resolvesGeminiAppWithCompanionsAndRoutesProxyDoHInBothCores() {
        val installed = setOf(
            "com.google.android.apps.bard",
            "com.google.android.googlequicksearchbox",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.webview"
        )
        val geminiRules = com.example.data.RulePresetEngine.resolveRules(
            com.example.data.RulePreset.GEMINI_GOOGLE,
            installed
        ).mapIndexed { idx, spec ->
            RoutingRule(id = (idx + 1).toLong(), type = spec.type, value = spec.value, action = spec.action)
        }
        assertEquals(listOf("com.google.android.apps.bard"), geminiRules.map { it.value })
        assertTrue(geminiRules.all { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY })

        val expanded = com.example.data.AppDependencyResolver.expandAllowedPackages(
            selectedPackages = geminiRules.map { it.value },
            isInstalled = { it in installed }
        )
        assertTrue(expanded.allPackages.contains("com.google.android.apps.bard"))
        assertTrue(expanded.companionPackages.contains("com.google.android.googlequicksearchbox"))
        assertTrue(expanded.companionPackages.contains("com.google.android.gms"))
        assertTrue(expanded.companionPackages.contains("com.google.android.gsf"))
        assertTrue(expanded.companionPackages.contains("com.google.android.webview"))

        val xhttpProfile = VlessProfile.createSecure(
            name = "Gemini-XHTTP",
            server = "vpn.example.com",
            port = 443,
            uuidStr = "12345678-1234-1234-1234-123456789abc",
            type = "xhttp",
            security = "reality",
            sni = "dl.google.com",
            pbkStr = "dGVzdC1wdWJsaWMta2V5LTMyLWJ5dGVzLTAxMjM0NTY",
            sid = "1a2b3c4d",
            path = "/ai"
        )
        val xrayJson = JSONObject(
            XrayConfigGenerator.generate(
                profile = xhttpProfile,
                routingMode = "RULE",
                rules = geminiRules,
                dnsLeakProtection = true,
                blockIpv6 = true,
                serverIp = "203.0.113.20",
                hasGeoAssets = false,
                effectivePerAppProxy = true,
                localDnsIp = "192.168.1.1"
            )
        )
        val xrayDns = xrayJson.getJSONObject("dns")
        val xrayServers = xrayDns.getJSONArray("servers")
        val hasProxyDoH = (0 until xrayServers.length()).any { idx ->
            xrayServers.optJSONObject(idx)?.optString("address") == "https://1.1.1.1/dns-query"
        }
        val xrayRouting = xrayJson.getJSONObject("routing").getJSONArray("rules")
        assertEquals("dns-remote", xrayDns.getString("tag"))
        assertTrue("Expected remote DoH server in Xray DNS config", hasProxyDoH)
        assertEquals("proxy", xrayRouting.getJSONObject(xrayRouting.length() - 1).getString("outboundTag"))

        val tcpProfile = VlessProfile.createSecure(
            name = "Gemini-TCP",
            server = "vpn.example.com",
            port = 443,
            uuidStr = "12345678-1234-1234-1234-123456789abc",
            type = "tcp",
            security = "reality",
            sni = "dl.google.com",
            pbkStr = "dGVzdC1wdWJsaWMta2V5LTMyLWJ5dGVzLTAxMjM0NTY",
            sid = "1a2b3c4d"
        )
        val sbJson = JSONObject(
            SingBoxConfigGenerator.generate(
                profile = tcpProfile,
                routingMode = "RULE",
                rules = geminiRules,
                dnsLeakProtection = true,
                blockIpv6 = true,
                serverIp = "203.0.113.20",
                effectivePerAppProxy = true,
                localDnsIp = "192.168.1.1"
            )
        )
        val sbDns = sbJson.getJSONObject("dns")
        val sbRoute = sbJson.getJSONObject("route")
        assertEquals("remote-dns", sbDns.getString("final"))
        assertEquals("proxy", sbRoute.getString("final"))
    }

    @Test
    fun editProfileDialog_validatesXhttpExtraJsonAndSavesSpiderX() {
        val sample = VlessUrlParser.parse(
            "vless://12345678-1234-1234-1234-123456789abc@198.51.100.10:443?type=xhttp&security=reality&sni=dl.google.com&pbk=initialPbk#XhttpNode"
        )!!
        var savedExtra: String? = null
        var savedSpiderX: String? = null

        composeTestRule.setContent {
            MyApplicationTheme {
                EditProfileDialog(
                    profile = sample,
                    onSave = { form ->
                        savedExtra = form.extra
                        savedSpiderX = form.spiderX
                    },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsEnabled()

        // Invalid JSON disables Save button
        composeTestRule.onNodeWithTag("edit_profile_extra").performScrollTo().performTextInput("{broken json")
        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsNotEnabled()

        // Valid JSON re-enables Save button
        composeTestRule.onNodeWithTag("edit_profile_extra").performScrollTo().performTextReplacement("{\"noGRPCHeader\":true}")
        composeTestRule.onNodeWithTag("edit_profile_spx").performScrollTo().performTextReplacement("/custom-spx")
        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsEnabled().performClick()

        assertEquals("{\"noGRPCHeader\":true}", savedExtra)
        assertEquals("/custom-spx", savedSpiderX)
    }

    @Test
    fun subscriptionLifecycle_replacesSubProfilesAtomicallyAndPreservesManualProfiles() = runBlocking {
        val manualProfile = VlessProfile.createSecure(
            name = "Manual-VLESS",
            server = "198.51.100.1",
            port = 443,
            uuidStr = "12345678-1234-1234-1234-123456789abc",
            type = "tcp",
            security = "reality",
            pbkStr = "testPbk"
        )
        profileRepo.insert(manualProfile)

        val sub = Subscription(
            name = "Test Sub",
            url = "https://sub.example.com/feed",
            totalBytes = 10_000_000L,
            downloadBytes = 2_500_000L,
            profileCount = 2
        )
        val subId = subRepo.upsert(sub)
        val firstBatch = listOf(
            VlessProfile.createSecure(
                name = "Sub-Node-1",
                server = "198.51.100.10",
                port = 443,
                uuidStr = "11111111-2222-3333-4444-555555555555",
                type = "tcp",
                security = "tls",
                subscriptionId = subId
            ),
            VlessProfile.createSecure(
                name = "Sub-Node-2",
                server = "198.51.100.20",
                port = 443,
                uuidStr = "hy2Pass",
                protocol = VlessProfile.PROTOCOL_HYSTERIA2,
                type = "quic",
                security = "tls",
                subscriptionId = subId
            )
        )
        profileRepo.replaceSubscriptionProfiles(subId, firstBatch)
        val subNode2Id = profileRepo.getAllProfiles().first { it.server == "198.51.100.20" }.id
        profileRepo.selectProfile(subNode2Id)

        // Refresh subscription with updated list containing Sub-Node-2 (renamed) + Sub-Node-3
        val secondBatch = listOf(
            VlessProfile.createSecure(
                name = "Sub-Node-2-Updated",
                server = "198.51.100.20",
                port = 443,
                uuidStr = "hy2Pass",
                protocol = VlessProfile.PROTOCOL_HYSTERIA2,
                type = "quic",
                security = "tls",
                subscriptionId = subId
            ),
            VlessProfile.createSecure(
                name = "Sub-Node-3",
                server = "198.51.100.30",
                port = 8443,
                uuidStr = "99999999-2222-3333-4444-555555555555",
                type = "tcp",
                security = "tls",
                subscriptionId = subId
            )
        )
        profileRepo.replaceSubscriptionProfiles(subId, secondBatch)

        val allAfterRefresh = profileRepo.getAllProfiles()
        assertEquals(3, allAfterRefresh.size) // 1 manual + 2 sub
        assertTrue(allAfterRefresh.any { it.name == "Manual-VLESS" && it.subscriptionId == null })
        // Selection preserved on matching server:port:protocol (Sub-Node-2)
        val selected = profileRepo.getSelectedProfile()
        assertNotNull(selected)
        assertEquals("198.51.100.20", selected!!.server)

        // Delete subscription -> manual profile remains intact
        profileRepo.deleteBySubscriptionId(subId)
        val storedSub = subRepo.getById(subId)
        assertNotNull(storedSub)
        subRepo.delete(storedSub!!)
        val remaining = profileRepo.getAllProfiles()
        assertEquals(1, remaining.size)
        assertEquals("Manual-VLESS", remaining.first().name)
    }

    @Test
    fun deepLink_queuesAndImportsHysteria2Profile() {
        val hy2Uri = "hy2://deepPass@hy2.deep.example.com:443?sni=hy2.deep.example.com&mport=30000-40000#DeepHY2"
        viewModel.handleIncomingDeepLink(hy2Uri)
        assertEquals(hy2Uri, viewModel.pendingDeepLinkUri.value)

        viewModel.confirmImportPendingDeepLink()
        awaitCondition { runBlocking { profileRepo.getAllProfiles().size == 1 } }
        assertNull(viewModel.pendingDeepLinkUri.value)
        val imported = runBlocking { profileRepo.getAllProfiles().first() }
        assertTrue(imported.isHysteria2)
        assertEquals("DeepHY2", imported.name)
        assertEquals("30000-40000", imported.mport)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun settingsScreen_triggersQuickTilePinAndPersistsBootAutoStart() {
        var pinClicked = false
        var vpnSettingsClicked = false

        composeTestRule.setContent {
            MyApplicationTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    onRequestPinQuickTile = { pinClicked = true },
                    onOpenVpnSettings = { vpnSettingsClicked = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("pin_quick_tile_button").performScrollTo().performClick()
        assertTrue(pinClicked)

        composeTestRule.onNodeWithTag("switch_auto_connect_boot").performScrollTo().performClick()
        awaitCondition { viewModel.autoConnectOnBootEnabled.value }
        assertTrue(viewModel.autoConnectOnBootEnabled.value)

        composeTestRule.onNodeWithTag("open_vpn_settings_button").performScrollTo().performClick()
        assertTrue(vpnSettingsClicked)
    }

    @Test
    fun editProfileDialog_switchesToHysteria2AndValidatesSalamanderPassword() {
        val sample = VlessProfile.createSecure(
            name = "Starter",
            server = "hy2.example.com",
            port = 443,
            uuidStr = "myPass",
            type = "tcp",
            security = "tls"
        )
        var savedProtocol: String? = null
        var savedMport: String? = null
        var savedObfsPass: String? = null

        composeTestRule.setContent {
            MyApplicationTheme {
                EditProfileDialog(
                    profile = sample,
                    onSave = { form ->
                        savedProtocol = form.protocol
                        savedMport = form.mport
                        savedObfsPass = form.obfsPassword
                    },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("edit_protocol_hysteria2").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("edit_profile_mport").performScrollTo().performTextInput("20000-30000")
        composeTestRule.onNodeWithTag("edit_obfs_salamander").performScrollTo().performClick()
        // Empty Salamander password disables Save
        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("edit_profile_obfs_password").performScrollTo().performTextInput("salSecret")
        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsEnabled().performClick()

        assertEquals(VlessProfile.PROTOCOL_HYSTERIA2, savedProtocol)
        assertEquals("20000-30000", savedMport)
        assertEquals("salSecret", savedObfsPass)
    }

    @Test
    fun pingAndTelegramRoutingFixes_arePresentAndValidForBothCores() {
        val tgPreset = com.example.data.RulePreset.TELEGRAM
        assertTrue(tgPreset.candidatePackages.contains("org.telegram.messenger"))
        assertTrue(tgPreset.candidatePackages.contains("org.telegram.messenger.web"))
        assertTrue(tgPreset.candidatePackages.contains("org.thunderdog.challegram"))

        val tgRules = com.example.data.RulePresetEngine.resolveRules(
            tgPreset,
            setOf("org.telegram.messenger")
        ).mapIndexed { idx, spec ->
            RoutingRule(id = (idx + 1).toLong(), type = spec.type, value = spec.value, action = spec.action)
        }
        assertEquals(listOf("org.telegram.messenger"), tgRules.map { it.value })

        val domainVlessProfile = VlessProfile.createSecure(
            name = "TG-XHTTP",
            server = "vpn.example.com",
            port = 443,
            uuidStr = "12345678-1234-1234-1234-123456789abc",
            type = "xhttp",
            security = "reality",
            sni = "dl.google.com",
            pbkStr = "dGVzdC1wdWJsaWMta2V5LTMyLWJ5dGVzLTAxMjM0NTY",
            sid = "1a2b3c4d",
            path = "/tg"
        )
        val xrayJson = JSONObject(
            XrayConfigGenerator.generate(
                profile = domainVlessProfile,
                routingMode = "RULE",
                rules = tgRules,
                dnsLeakProtection = true,
                blockIpv6 = true,
                serverIp = "203.0.113.20",
                hasGeoAssets = false,
                effectivePerAppProxy = true,
                localDnsIp = "192.168.1.1"
            )
        )
        // 1) probe-in must be rule index 0 in Xray
        val xrayRules = xrayJson.getJSONObject("routing").getJSONArray("rules")
        assertEquals("probe-in", xrayRules.getJSONObject(0).getJSONArray("inboundTag").getString(0))
        assertEquals("proxy", xrayRules.getJSONObject(0).getString("outboundTag"))

        // 2) socks-in sniffing must have routeOnly = true so Telegram MTProto IPs are never overwritten
        val socksIn = xrayJson.getJSONArray("inbounds").getJSONObject(0)
        assertTrue(socksIn.getJSONObject("sniffing").getBoolean("routeOnly"))

        // 3) dns.hosts maps domain server -> resolved IP, and custom localDnsIp is present
        val xrayDns = xrayJson.getJSONObject("dns")
        assertEquals("203.0.113.20", xrayDns.getJSONObject("hosts").getString("vpn.example.com"))
        assertTrue(xrayDns.getJSONArray("servers").toString().contains("192.168.1.1"))
        assertEquals("proxy", xrayRules.getJSONObject(xrayRules.length() - 1).getString("outboundTag"))

        val domainTcpProfile = VlessProfile.createSecure(
            name = "TG-TCP",
            server = "vpn.example.com",
            port = 443,
            uuidStr = "12345678-1234-1234-1234-123456789abc",
            type = "tcp",
            security = "reality",
            sni = "dl.google.com",
            pbkStr = "dGVzdC1wdWJsaWMta2V5LTMyLWJ5dGVzLTAxMjM0NTY",
            sid = "1a2b3c4d"
        )
        val sbJson = JSONObject(
            SingBoxConfigGenerator.generate(
                profile = domainTcpProfile,
                routingMode = "RULE",
                rules = tgRules,
                dnsLeakProtection = true,
                blockIpv6 = true,
                serverIp = "203.0.113.20",
                effectivePerAppProxy = true,
                localDnsIp = "192.168.1.1"
            )
        )
        // 1) probe-in must be rule index 0 in sing-box
        val sbRules = sbJson.getJSONObject("route").getJSONArray("rules")
        assertEquals("probe-in", sbRules.getJSONObject(0).getJSONArray("inbound").getString(0))
        assertEquals("proxy", sbRules.getJSONObject(0).getString("outbound"))

        // 2) IPv6 block rule must use action = "reject" for immediate Happy Eyeballs fallback
        val ipv6Rule = (0 until sbRules.length())
            .map { sbRules.getJSONObject(it) }
            .firstOrNull { it.optInt("ip_version", 0) == 6 }
        assertNotNull(ipv6Rule)
        assertEquals("reject", ipv6Rule!!.getString("action"))

        // 3) proxy outbound uses hosts-dns, local-dns uses custom localDnsIp, and final routes through proxy
        val sbProxyOut = sbJson.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("hosts-dns", sbProxyOut.getString("domain_resolver"))
        val sbDnsStr = sbJson.getJSONObject("dns").toString()
        assertTrue(sbDnsStr.contains("192.168.1.1"))
        assertEquals("proxy", sbJson.getJSONObject("route").getString("final"))
    }

    @Test
    fun xray26FeaturesAndTunnelHealth_workEndToEnd() {
        val pqUri = "vless://12345678-1234-1234-1234-123456789abc@203.0.113.50:443?" +
            "type=xhttp&mode=auto&path=%2Fpqpath&security=reality&encryption=none" +
            "&pbk=dGVzdC1wdWJsaWMta2V5LTMyLWJ5dGVzLTAxMjM0NTY&fp=chrome" +
            "&sni=dl.google.com&sid=1a2b3c4d&pqv=testMldsa65VerifyKey123#PQ-Node"
        val parsed = VlessUrlParser.parse(pqUri)
        assertNotNull(parsed)
        assertEquals("testMldsa65VerifyKey123", parsed!!.pqv)
        assertEquals("none", parsed.encryption)
        assertTrue(parsed.usesXrayCore)

        // Round-trip serialization preserves pqv
        val reEncoded = VlessUrlParser.toUrl(parsed)
        assertTrue(reEncoded.contains("pqv=testMldsa65VerifyKey123"))
        assertEquals("testMldsa65VerifyKey123", VlessUrlParser.parse(reEncoded)?.pqv)

        // TCP profile with pqv also routes to Xray-core automatically
        val tcpWithPqv = VlessProfile.createSecure(
            name = "TCP-PQ",
            server = "203.0.113.51",
            port = 443,
            uuidStr = "12345678-1234-1234-1234-123456789abc",
            type = "tcp",
            security = "reality",
            pbkStr = "dGVzdC1wdWJsaWMta2V5LTMyLWJ5dGVzLTAxMjM0NTY",
            pqv = "verifyKey"
        )
        assertTrue(tcpWithPqv.usesXrayCore)

        // Generated Xray JSON has top-level dns.tag = "dns-remote", port-scoped dns-remote rules, and mldsa65Verify
        val xrayJson = JSONObject(
            XrayConfigGenerator.generate(
                profile = parsed,
                routingMode = "RULE",
                rules = emptyList(),
                dnsLeakProtection = true,
                blockIpv6 = true,
                serverIp = "203.0.113.50",
                hasGeoAssets = false,
                effectivePerAppProxy = true,
                localDnsIp = "192.168.1.1"
            )
        )
        val dnsObj = xrayJson.getJSONObject("dns")
        assertEquals("dns-remote", dnsObj.getString("tag"))

        val proxyOutbound = xrayJson.getJSONArray("outbounds").getJSONObject(0)
        val realitySettings = proxyOutbound.getJSONObject("streamSettings").getJSONObject("realitySettings")
        assertEquals("testMldsa65VerifyKey123", realitySettings.getString("mldsa65Verify"))
        val userObj = proxyOutbound.getJSONObject("settings").getJSONArray("vnext")
            .getJSONObject(0).getJSONArray("users").getJSONObject(0)
        assertEquals("none", userObj.getString("encryption"))

        val routingRules = xrayJson.getJSONObject("routing").getJSONArray("rules")
        val dns443Rule = (0 until routingRules.length()).map { routingRules.getJSONObject(it) }
            .firstOrNull { it.optJSONArray("inboundTag")?.optString(0) == "dns-remote" && it.optString("port") == "443" }
        val dns53Rule = (0 until routingRules.length()).map { routingRules.getJSONObject(it) }
            .firstOrNull { it.optJSONArray("inboundTag")?.optString(0) == "dns-remote" && it.optString("port") == "53" }
        assertNotNull(dns443Rule)
        assertEquals("proxy", dns443Rule!!.getString("outboundTag"))
        assertNotNull(dns53Rule)
        assertEquals("direct", dns53Rule!!.getString("outboundTag"))

        // TunnelHealthClassifier detects REALITY rejection from real Xray logs
        val realityWarning = com.example.vpn.TunnelHealthClassifier.classifyLogLine(
            "2026/12/10 20:51:40.265 [Info] transport/internet/splithttp: failed to POST https://example.com/ > transport/internet/reality: REALITY: processed invalid connection"
        )
        assertNotNull(realityWarning)
        assertEquals(com.example.vpn.TunnelWarningCode.REALITY_HANDSHAKE, realityWarning!!.code)

        // TunnelHealthWarningCard renders and triggers Reconnect + Diagnostics callbacks
        var reconnected = false
        var openedDiagnostics = false
        composeTestRule.setContent {
            MyApplicationTheme {
                com.example.ui.screens.TunnelHealthWarningCard(
                    warning = realityWarning,
                    onReconnect = { reconnected = true },
                    onOpenDiagnostics = { openedDiagnostics = true }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tunnel_health_warning_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("warning_reconnect_button").performClick()
        composeTestRule.onNodeWithTag("warning_diagnostics_button").performClick()
        assertTrue(reconnected)
        assertTrue(openedDiagnostics)
    }

    @Test
    fun alwaysOnAndNetworkAdaptation_edgeCases() {
        // Always-on VPN start actions
        assertTrue(com.example.vpn.VlessVpnService.isAlwaysOnStartAction(null))
        assertTrue(com.example.vpn.VlessVpnService.isAlwaysOnStartAction(android.net.VpnService.SERVICE_INTERFACE))
        assertFalse(com.example.vpn.VlessVpnService.isAlwaysOnStartAction(com.example.vpn.VlessVpnService.ACTION_START))
        assertFalse(com.example.vpn.VlessVpnService.isAlwaysOnStartAction(com.example.vpn.VlessVpnService.ACTION_STOP))

        // Auto-reconfigure on MTU change (e.g. Wi-Fi 1420 -> LTE 1320)
        assertTrue(
            com.example.vpn.VlessVpnService.shouldReconfigureOnNetworkChange(
                previousMtu = 1420,
                newMtu = 1320,
                previousLocalDns = "192.168.1.1",
                newLocalDns = "192.168.1.1"
            )
        )
        // Auto-reconfigure on local DNS change (e.g. home router -> cellular ISP DNS)
        assertTrue(
            com.example.vpn.VlessVpnService.shouldReconfigureOnNetworkChange(
                previousMtu = 1420,
                newMtu = 1420,
                previousLocalDns = "192.168.1.1",
                newLocalDns = "10.0.0.1"
            )
        )
        // No unnecessary restart when new local DNS is blank and MTU is unchanged
        assertFalse(
            com.example.vpn.VlessVpnService.shouldReconfigureOnNetworkChange(
                previousMtu = 1420,
                newMtu = 1420,
                previousLocalDns = "192.168.1.1",
                newLocalDns = ""
            )
        )
        // No restart when nothing changed
        assertFalse(
            com.example.vpn.VlessVpnService.shouldReconfigureOnNetworkChange(
                previousMtu = 1420,
                newMtu = 1420,
                previousLocalDns = "192.168.1.1",
                newLocalDns = "192.168.1.1"
            )
        )
    }

    @Test
    fun smartUriExtractionAndMportValidation_edgeCases() {
        val messyTelegramMessage = """
            Привет! Вот твои новые ключи для VPN:
            Основной сервер: vless://12345678-1234-1234-1234-123456789abc@203.0.113.10:443?type=tcp&security=reality&pbk=publicKey123456&sni=dl.google.com#MainServer,
            А вот запасной Hysteria 2:
            hy2://superSecret99@203.0.113.11:443?sni=cdn.example.com&mport=20000-50000#Backup HY2
            Если не заработает — пиши!
        """.trimIndent()

        val parsed = VlessUrlParser.parseMultiple(messyTelegramMessage)
        assertEquals(0, parsed.errorCount)
        assertEquals(2, parsed.profiles.size)
        assertEquals("MainServer", parsed.profiles[0].name)
        assertEquals("Backup HY2", parsed.profiles[1].name)
        assertTrue(parsed.profiles[1].isHysteria2)
        assertEquals("20000-50000", parsed.profiles[1].mport)

        // mport validation
        assertTrue(VlessUrlParser.isValidMport(""))
        assertTrue(VlessUrlParser.isValidMport("20000-50000"))
        assertTrue(VlessUrlParser.isValidMport("20000:30000,40000,45000-46000"))
        assertFalse(VlessUrlParser.isValidMport("50000-20000"))
        assertFalse(VlessUrlParser.isValidMport("0-100"))
        assertFalse(VlessUrlParser.isValidMport("70000"))
        assertFalse(VlessUrlParser.isValidMport("abc-def"))
        assertFalse(VlessUrlParser.isValidMport("20000-"))

        // EditProfileDialog enforces mport validation inline
        val hy2Profile = parsed.profiles[1]
        composeTestRule.setContent {
            MyApplicationTheme {
                EditProfileDialog(
                    profile = hy2Profile,
                    onSave = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("edit_profile_mport").performScrollTo().performTextReplacement("50000-10000")
        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("edit_profile_mport").performScrollTo().performTextReplacement("20000-35000")
        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsEnabled()
    }

    @Test
    fun secretRedactionAndDiagnosticReport_hidesAllSensitiveCredentials() {
        com.example.log.VpnLogger.init(app)
        val raw = """
            vless://a5b4c3d2-1111-2222-3333-44445555ab89@vpn.example.com:443?pbk=tjB9secretPublicKeyValue5qE0&sid=deadbeef12&pqv=pqSecretKey999
            hy2://mySecretHy2Pass@hy2.example.com:443?obfs=salamander&obfs-password=salamanderPass77&token=bearerTok123
            {"password":"hy2JsonPassword","public_key":"tjB9secretPublicKeyValue5qE0","short_id":"deadbeef12","mldsa65Verify":"pqSecretKey999","obfsPassword":"salamanderPass77"}
        """.trimIndent()

        val redacted = com.example.log.VpnLogger.redactSecrets(raw)
        assertFalse("UUID must be masked", redacted.contains("a5b4c3d2-1111-2222-3333-44445555ab89"))
        assertFalse("HY2 URI password must be masked", redacted.contains("mySecretHy2Pass"))
        assertFalse("JSON password must be masked", redacted.contains("hy2JsonPassword"))
        assertFalse("pbk must be masked", redacted.contains("tjB9secretPublicKeyValue5qE0"))
        assertFalse("short_id must be masked", redacted.contains("deadbeef12"))
        assertFalse("pqv must be masked", redacted.contains("pqSecretKey999"))
        assertFalse("obfs-password must be masked", redacted.contains("salamanderPass77"))
        assertFalse("query token must be masked", redacted.contains("bearerTok123"))

        // FileProvider share intent is valid and grants read permission
        val shareIntent = viewModel.createShareDiagnosticsIntent(app)
        assertNotNull(shareIntent)
        assertEquals(android.content.Intent.ACTION_SEND, shareIntent!!.action)
        assertTrue((shareIntent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        val streamUri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            shareIntent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            shareIntent.getParcelableExtra(android.content.Intent.EXTRA_STREAM)
        }
        assertNotNull(streamUri)
        assertEquals("content", streamUri!!.scheme)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun dashboardHeroEmptyState_displaysAddKeyCtaAndNavigates() {
        var navigatedToProfiles = false
        composeTestRule.setContent {
            MyApplicationTheme {
                com.example.ui.screens.DashboardScreen(
                    viewModel = viewModel,
                    onNavigateToProfiles = { navigatedToProfiles = true }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("hero_status_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("empty_add_key_cta").assertIsDisplayed().performClick()
        assertTrue(navigatedToProfiles)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun rulesScreen_filtersInstalledAppsByChipsAndSearchQuery() {
        val sampleApps = listOf(
            com.example.data.InstalledApp("org.telegram.messenger", "Telegram", null, isSystemApp = false, currentAction = RoutingRule.ACTION_PROXY),
            com.example.data.InstalledApp("com.google.android.apps.bard", "Gemini", null, isSystemApp = true, currentAction = RoutingRule.ACTION_PROXY),
            com.example.data.InstalledApp("com.android.chrome", "Chrome", null, isSystemApp = true, currentAction = null),
            com.example.data.InstalledApp("com.spotify.music", "Spotify", null, isSystemApp = false, currentAction = null)
        )

        // Pure helper filtering & pinning checks
        val allPinned = com.example.ui.screens.filterInstalledApps(sampleApps, com.example.ui.screens.AppListFilter.ALL, "")
        assertEquals(
            listOf("com.google.android.apps.bard", "org.telegram.messenger", "com.android.chrome", "com.spotify.music"),
            allPinned.map { it.packageName }
        )
        val proxyOnly = com.example.ui.screens.filterInstalledApps(sampleApps, com.example.ui.screens.AppListFilter.PROXY, "")
        assertEquals(2, proxyOnly.size)
        val userOnly = com.example.ui.screens.filterInstalledApps(sampleApps, com.example.ui.screens.AppListFilter.USER, "")
        assertEquals(setOf("org.telegram.messenger", "com.spotify.music"), userOnly.map { it.packageName }.toSet())
        // Active search always finds system apps (e.g. Gemini) even when USER filter is selected
        val searchGemini = com.example.ui.screens.filterInstalledApps(sampleApps, com.example.ui.screens.AppListFilter.USER, "bard")
        assertEquals(listOf("com.google.android.apps.bard"), searchGemini.map { it.packageName })

        runBlocking {
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_PROCESS, "org.telegram.messenger", RoutingRule.ACTION_PROXY)
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_PROCESS, "com.google.android.apps.bard", RoutingRule.ACTION_PROXY)
        }

        composeTestRule.setContent {
            MyApplicationTheme {
                RulesScreen(viewModel = viewModel)
            }
        }
        awaitCondition { viewModel.routingRules.value.size == 2 }
        composeTestRule.waitForIdle()

        // Filter by "В VPN" chip: both selected apps visible
        composeTestRule.onNodeWithTag("apps_filter_proxy").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("app_row_org.telegram.messenger").assertIsDisplayed()
        composeTestRule.onNodeWithTag("app_row_com.google.android.apps.bard").assertIsDisplayed()

        // Search by package substring finds Gemini and hides Telegram
        composeTestRule.onNodeWithTag("app_search_input").performTextInput("bard")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("app_row_com.google.android.apps.bard").assertIsDisplayed()
        composeTestRule.onNodeWithTag("app_row_org.telegram.messenger").assertDoesNotExist()

        // Unmatched query -> shows empty filter state and reset button restores full list
        composeTestRule.onNodeWithTag("app_search_input").performTextReplacement("nonexistent-app-xyz")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("apps_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reset_apps_filter_button").assertHeightIsAtLeast(48.dp).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("app_row_org.telegram.messenger").assertIsDisplayed()
    }

    @Test
    fun appTelemetry_batchesLogsFlushesUrgentErrorsAndRedactsPayloads() {
        val events = mutableListOf<Pair<String, String>>()
        val errors = mutableListOf<Triple<String, String, Throwable?>>()
        val env = mutableMapOf<String, String>()
        var flushCount = 0

        val testSink = object : com.example.telemetry.AppTelemetry.TelemetrySink {
            override fun reportEvent(name: String, payloadJson: String) {
                events.add(name to payloadJson)
            }

            override fun reportError(groupIdentifier: String, message: String, throwable: Throwable?) {
                errors.add(Triple(groupIdentifier, message, throwable))
            }

            override fun putEnvironment(key: String, value: String) {
                env[key] = value
            }

            override fun flushBuffer() {
                flushCount++
            }
        }

        try {
            // No-op before sink is installed
            com.example.telemetry.AppTelemetry.resetForTest()
            assertFalse(com.example.telemetry.AppTelemetry.isEnabled)
            com.example.telemetry.AppTelemetry.trackEvent("ignored_event", mapOf("k" to "v"))
            assertTrue(events.isEmpty())

            // Install mock sink to verify end-to-end batching, redaction, and error enrichment
            com.example.telemetry.AppTelemetry.installTestSink(testSink)
            assertTrue(com.example.telemetry.AppTelemetry.isEnabled)

            com.example.telemetry.AppTelemetry.updateVpnEnvironment(
                state = "CONNECTED",
                routingMode = "RULE",
                coreEngine = "xray",
                protocol = "vless",
                selectedAppsCount = 3,
                activeMtu = 1420
            )
            assertEquals("CONNECTED", env["vpn_state"])
            assertEquals("RULE", env["routing_mode"])
            assertEquals("3", env["selected_apps_count"])

            // 19 normal lines stay buffered; 20th line triggers threshold batch flush
            repeat(com.example.telemetry.AppTelemetry.BATCH_FLUSH_THRESHOLD - 1) { idx ->
                com.example.telemetry.AppTelemetry.recordLogLine("12:00:$idx [VPN] Heartbeat line #$idx")
            }
            assertTrue(events.none { it.first == "diagnostic_log_batch" })

            // Noisy Core accepted line must NOT trigger threshold flush
            com.example.telemetry.AppTelemetry.recordLogLine("12:00:59 [Core] INFO inbound/mixed[mixed-in]: accepted tcp:1.2.3.4:443")
            assertTrue(events.none { it.first == "diagnostic_log_batch" })

            // 20th meaningful line triggers threshold batch
            com.example.telemetry.AppTelemetry.recordLogLine("12:01:00 [VPN] Connected IP сервера vpn.myserver.net -> 203.0.113.99")
            val thresholdBatch = events.lastOrNull { it.first == "diagnostic_log_batch" }
            assertNotNull(thresholdBatch)
            val batchJson = JSONObject(thresholdBatch!!.second)
            assertEquals("threshold", batchJson.getString("trigger"))
            assertEquals(com.example.telemetry.AppTelemetry.BATCH_FLUSH_THRESHOLD, batchJson.getInt("line_count"))
            assertFalse("Server IP must be redacted in log batch", batchJson.getString("lines").contains("203.0.113.99"))
            assertFalse("Server host must be redacted in log batch", batchJson.getString("lines").contains("vpn.myserver.net"))

            // Urgent error line flushes immediately without waiting for threshold
            com.example.telemetry.AppTelemetry.recordLogLine("12:01:05 [Core] REALITY: processed invalid connection")
            val urgentBatch = events.lastOrNull { it.first == "diagnostic_log_batch" }
            assertNotNull(urgentBatch)
            assertEquals("urgent_error", JSONObject(urgentBatch!!.second).getString("trigger"))

            // trackError reports diagnostic_error with redacted log tail, calls reportError, and flushes buffer
            val boom = IllegalStateException("Failed for vless://a5b4c3d2-1111-2222-3333-44445555ab89@198.51.100.7:443?pbk=superSecretPbk123456")
            com.example.telemetry.AppTelemetry.trackError(
                groupId = "vpn_connect_failure_tun",
                message = "TUN failed on 198.51.100.7",
                throwable = boom,
                extras = mapOf("core" to "xray"),
                recentLogs = listOf("12:01:06 [VPN] ОШИБКА подключения к 198.51.100.7")
            )
            val errorEvent = events.lastOrNull { it.first == "diagnostic_error" }
            assertNotNull(errorEvent)
            val errJson = JSONObject(errorEvent!!.second)
            assertEquals("vpn_connect_failure_tun", errJson.getString("error_group"))
            assertFalse(errJson.toString().contains("198.51.100.7"))
            assertFalse(errJson.toString().contains("a5b4c3d2-1111-2222-3333-44445555ab89"))
            assertFalse(errJson.toString().contains("superSecretPbk123456"))
            assertTrue(errJson.getString("log_tail").contains("ОШИБКА"))
            assertEquals(1, errors.size)
            assertEquals("vpn_connect_failure_tun", errors[0].first)
            assertTrue(flushCount > 0)
        } finally {
            com.example.telemetry.AppTelemetry.resetForTest()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h640dp")
    fun compactPhoneLayout_dashboardAndProfilesButtonsMeet48dpTouchTargets() {
        val subId = runBlocking {
            subRepo.upsert(
                Subscription(
                    name = "CompactSub",
                    url = "https://example.com/sub",
                    profileCount = 2
                )
            )
        }
        val p1Id = runBlocking {
            profileRepo.insert(
                VlessProfile.createSecure(
                    name = "Frankfurt Primary Ultra Fast Node",
                    server = "de1.example.com",
                    port = 443,
                    uuidStr = "a5b4c3d2-1111-2222-3333-44445555ab89",
                    type = "xhttp",
                    security = "reality",
                    pbkStr = "tjB9testPbk",
                    subscriptionId = subId,
                    isSelected = true
                )
            )
        }
        runBlocking {
            profileRepo.insert(
                VlessProfile.createSecure(
                    name = "Helsinki HY2 Node",
                    server = "fi1.example.com",
                    port = 8443,
                    uuidStr = "hy2pass",
                    protocol = VlessProfile.PROTOCOL_HYSTERIA2,
                    type = "quic",
                    security = "tls",
                    mport = "20000-30000",
                    subscriptionId = subId
                )
            )
            profileRepo.selectProfile(p1Id)
        }

        var navigatedDiagnostics = false
        val activeTab = androidx.compose.runtime.mutableStateOf("DASHBOARD")

        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                when (activeTab.value) {
                    "DASHBOARD" -> com.example.ui.screens.DashboardScreen(
                        viewModel = viewModel,
                        onNavigateToProfiles = {},
                        onNavigateToDiagnostics = { navigatedDiagnostics = true }
                    )
                    "PROFILES" -> com.example.ui.screens.ProfilesScreen(viewModel = viewModel)
                    "SETTINGS" -> SettingsScreen(
                        viewModel = viewModel,
                        initialExpandDiagnostics = true,
                        onShareDiagnostics = {}
                    )
                }
            }
        }
        awaitCondition { viewModel.allProfiles.value.size == 2 }
        composeTestRule.waitForIdle()

        // Dashboard compact layout touch targets
        composeTestRule.onNodeWithTag("vpn_connect_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("mode_rule_chip").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("mode_global_chip").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("latency_chip").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("profile_selector_card").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        // Switch to Profiles on compact 360dp width with both Subscription + 2 Profiles
        activeTab.value = "PROFILES"
        composeTestRule.waitForIdle()
        awaitCondition { viewModel.allSubscriptions.value.size == 1 }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("refresh_all_subscriptions_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("ping_all_profiles_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("import_profile_fab").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("profile_menu_$p1Id").assertTouchHeightIsEqualTo(48.dp)

        // Switch to Settings with initialExpandDiagnostics = true
        activeTab.value = "SETTINGS"
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("app_update_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("check_updates_button").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("settings_live_log_feed").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("pin_quick_tile_button").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("open_vpn_settings_button").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("diagnostics_log_toggle").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("share_diagnostics_button").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("copy_diagnostics_button").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("clear_logs_settings_button").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("reset_settings_button").performScrollTo().assertHeightIsAtLeast(48.dp)
        assertFalse(navigatedDiagnostics)
    }

    @Test
    fun roomMigrationChain_v1ToV7_preservesProfilesAndAppRulesWithoutDataLoss() {
        val dbName = "migration_v1_to_v7_test_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // 1. Seed a genuine SQLite v1 database matching the initial v1 schema
        val rawDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE vless_profiles (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    name TEXT NOT NULL,
                    server TEXT NOT NULL,
                    port INTEGER NOT NULL,
                    uuidEncrypted TEXT NOT NULL,
                    type TEXT NOT NULL,
                    security TEXT NOT NULL,
                    sni TEXT NOT NULL,
                    pbkEncrypted TEXT NOT NULL,
                    sid TEXT NOT NULL,
                    fp TEXT NOT NULL,
                    path TEXT NOT NULL,
                    serviceName TEXT NOT NULL,
                    host TEXT NOT NULL,
                    isSelected INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE routing_rules (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    type TEXT NOT NULL,
                    value TEXT NOT NULL,
                    action TEXT NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                INSERT INTO vless_profiles
                (name, server, port, uuidEncrypted, type, security, sni, pbkEncrypted, sid, fp, path, serviceName, host, isSelected)
                VALUES ('Legacy-Server', '203.0.113.10', 443, 'enc-uuid', 'tcp', 'reality', 'dl.google.com', 'enc-pbk', 'abcd', 'chrome', '', '', '', 1)
                """.trimIndent()
            )
            rawDb.execSQL(
                "INSERT INTO routing_rules (type, value, action) VALUES ('GEOSITE', 'private', 'DIRECT')"
            )
            rawDb.execSQL(
                "INSERT INTO routing_rules (type, value, action) VALUES ('PROCESS', 'com.google.android.apps.bard', 'PROXY')"
            )
            rawDb.version = 1
        } finally {
            rawDb.close()
        }

        // 2. Open with Room v7 using ALL_MIGRATIONS and non-destructive policy
        val migratedDb = androidx.room.Room.databaseBuilder(app, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .fallbackToDestructiveMigration(false)
            .allowMainThreadQueries()
            .build()

        try {
            val profiles = runBlocking { migratedDb.profileDao().getAllProfiles() }
            assertEquals("Existing v1 profile must survive full v1->v7 migration", 1, profiles.size)
            val p = profiles.first()
            assertEquals("Legacy-Server", p.name)
            assertEquals("203.0.113.10", p.server)
            assertEquals(443, p.port)
            assertTrue(p.isSelected)
            // Verify migrated default columns from v2..v7
            assertEquals("", p.flow)
            assertEquals("auto", p.xhttpMode)
            assertEquals("/", p.spiderX)
            assertEquals(VlessProfile.PROTOCOL_VLESS, p.protocol)
            assertNull(p.subscriptionId)
            assertEquals("none", p.encryption)
            assertEquals("", p.pqv)

            // Verify MIGRATION_1_2 cleaned legacy 'private' rule while preserving user's Per-App rule
            val rules = runBlocking { migratedDb.routingRuleDao().getAllRules() }
            assertEquals(1, rules.size)
            assertEquals(RoutingRule.TYPE_PROCESS, rules.first().type)
            assertEquals("com.google.android.apps.bard", rules.first().value)

            // Verify subscriptions table from MIGRATION_5_6 is fully functional
            val insertedSubId = runBlocking {
                migratedDb.subscriptionDao().insertSubscription(
                    Subscription(
                        name = "Post-Upgrade Sub",
                        url = "https://sub.example.com/upgraded",
                        profileCount = 3
                    )
                )
            }
            assertTrue(insertedSubId > 0L)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun appUpdateChecker_parsesGitHubReleasesJsonAndSelectsBestApk() {
        val Updater = com.example.network.AppUpdateChecker

        // 1. Newer release with multiple assets -> picks universal release APK and cleans markdown notes
        val newerJson = """
            {
              "tag_name": "v1.4.0",
              "draft": false,
              "html_url": "https://github.com/org/vlessok/releases/tag/v1.4.0",
              "body": "## Что нового\n- **Ускорен** туннель\n- Исправлены баги",
              "assets": [
                {
                  "name": "SHA256SUMS.txt",
                  "size": 256,
                  "browser_download_url": "https://github.com/org/vlessok/releases/download/v1.4.0/SHA256SUMS.txt"
                },
                {
                  "name": "vlessok-v1.4.0-debug.apk",
                  "size": 15000000,
                  "browser_download_url": "https://github.com/org/vlessok/releases/download/v1.4.0/vlessok-v1.4.0-debug.apk"
                },
                {
                  "name": "vlessok-v1.4.0-universal-release.apk",
                  "size": 18432000,
                  "browser_download_url": "https://github.com/org/vlessok/releases/download/v1.4.0/vlessok-v1.4.0-universal-release.apk"
                }
              ]
            }
        """.trimIndent()
        val available = Updater.parseReleaseJson(newerJson, currentVersion = "1.3.1")
        assertTrue(available is com.example.network.AppUpdateChecker.CheckResult.Available)
        val release = (available as com.example.network.AppUpdateChecker.CheckResult.Available).release
        assertEquals("v1.4.0", release.tagName)
        assertEquals("1.4.0", release.versionName)
        assertEquals("vlessok-v1.4.0-universal-release.apk", release.apkAssetName)
        assertEquals(18432000L, release.apkSizeBytes)
        assertEquals(
            "https://github.com/org/vlessok/releases/download/v1.4.0/vlessok-v1.4.0-universal-release.apk",
            release.downloadUrl
        )
        assertTrue(release.releaseNotes.contains("Ускорен туннель"))

        // 2. Newer release without APK asset falls back to release html_url
        val noAssetJson = """
            {
              "tag_name": "v1.5.0",
              "draft": false,
              "html_url": "https://github.com/org/vlessok/releases/tag/v1.5.0",
              "body": "",
              "assets": []
            }
        """.trimIndent()
        val fallbackRes = Updater.parseReleaseJson(noAssetJson, currentVersion = "1.3.1")
        assertTrue(fallbackRes is com.example.network.AppUpdateChecker.CheckResult.Available)
        assertEquals(
            "https://github.com/org/vlessok/releases/tag/v1.5.0",
            (fallbackRes as com.example.network.AppUpdateChecker.CheckResult.Available).release.downloadUrl
        )

        // 3. Draft release is ignored (UpToDate)
        val draftJson = """
            {
              "tag_name": "v9.9.9",
              "draft": true,
              "html_url": "https://github.com/org/vlessok/releases/tag/v9.9.9",
              "assets": []
            }
        """.trimIndent()
        assertTrue(Updater.parseReleaseJson(draftJson, currentVersion = "1.3.1") is com.example.network.AppUpdateChecker.CheckResult.UpToDate)

        // 4. Equal or older release -> UpToDate
        val sameJson = """
            {
              "tag_name": "v1.3.1",
              "draft": false,
              "html_url": "https://github.com/org/vlessok/releases/tag/v1.3.1",
              "assets": []
            }
        """.trimIndent()
        val upToDate = Updater.parseReleaseJson(sameJson, currentVersion = "1.3.1")
        assertTrue(upToDate is com.example.network.AppUpdateChecker.CheckResult.UpToDate)
        assertEquals("1.3.1", (upToDate as com.example.network.AppUpdateChecker.CheckResult.UpToDate).latestVersion)
    }

    @Test
    fun appTelemetry_repairsMissingBinaryDataDbWithoutTouchingUserOrHealthyDbs() {
        val metricaDir = java.io.File(app.noBackupFilesDir, "appmetrica/analytics/db").apply { mkdirs() }
        val brokenServiceDb = java.io.File(metricaDir, "service_main.db")
        val brokenWal = java.io.File(metricaDir, "service_main.db-wal")
        val healthyAutoInappDb = java.io.File(metricaDir, "auto_inapp.db")
        val healthyClientDb = java.io.File(metricaDir, "client.db")
        val userRoomDb = app.getDatabasePath("vpn_client_database").apply { parentFile?.mkdirs() }

        try {
            // 1. Broken service_main.db missing binary_data table + sidecar WAL
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(brokenServiceDb, null).use { db ->
                db.execSQL("CREATE TABLE IF NOT EXISTS preferences (key TEXT PRIMARY KEY, value TEXT, type INTEGER)")
            }
            brokenWal.writeText("stale-wal")

            // 2. Healthy auto_inapp.db with binary_data table
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(healthyAutoInappDb, null).use { db ->
                db.execSQL("CREATE TABLE IF NOT EXISTS binary_data (data_key TEXT PRIMARY KEY, value BLOB)")
            }

            // 3. Healthy client.db with preferences only (must NOT be removed!)
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(healthyClientDb, null).use { db ->
                db.execSQL("CREATE TABLE IF NOT EXISTS preferences (key TEXT PRIMARY KEY, value TEXT, type INTEGER)")
            }

            // 4. User's Room DB (must NEVER be touched!)
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(userRoomDb, null).use { db ->
                db.execSQL("CREATE TABLE IF NOT EXISTS vless_profiles (id INTEGER PRIMARY KEY)")
            }

            val repaired = com.example.telemetry.AppTelemetry.repairCorruptedAppMetricaDbsIfNeeded(app)
            assertEquals(1, repaired)
            assertFalse("Broken service_main.db missing binary_data must be removed", brokenServiceDb.exists())
            assertFalse("Stale WAL sidecar must be removed", brokenWal.exists())
            assertTrue("Healthy auto_inapp.db must stay intact", healthyAutoInappDb.exists())
            assertTrue("Healthy client.db must stay intact", healthyClientDb.exists())
            assertTrue("User vpn_client_database must never be touched", userRoomDb.exists())
        } finally {
            brokenServiceDb.delete()
            brokenWal.delete()
            healthyAutoInappDb.delete()
            healthyClientDb.delete()
            userRoomDb.delete()
        }
    }
}
