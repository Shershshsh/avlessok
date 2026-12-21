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
    fun configMatrixStressTest_allTransportsSecuritiesModesAndEdgeRules() {
        val transports = listOf("tcp", "xhttp", "splithttp", "ws", "grpc", "httpupgrade")
        val securities = listOf("reality", "tls", "none")
        val modes = listOf("GLOBAL", "RULE")

        val complexRules = listOf(
            RoutingRule(id = 1, type = RoutingRule.TYPE_GEOIP, value = "ru", action = RoutingRule.ACTION_DIRECT),
            RoutingRule(id = 2, type = RoutingRule.TYPE_GEOSITE, value = "youtube", action = RoutingRule.ACTION_PROXY),
            RoutingRule(id = 3, type = RoutingRule.TYPE_DOMAIN, value = "185.60.216.0/22", action = RoutingRule.ACTION_PROXY),
            RoutingRule(id = 4, type = RoutingRule.TYPE_DOMAIN, value = "8.8.4.4", action = RoutingRule.ACTION_DIRECT),
            RoutingRule(id = 5, type = RoutingRule.TYPE_DOMAIN, value = "ads.youtube.com", action = RoutingRule.ACTION_BLOCK),
            RoutingRule(id = 6, type = RoutingRule.TYPE_DOMAIN, value = "youtube.com", action = RoutingRule.ACTION_PROXY),
            RoutingRule(id = 7, type = RoutingRule.TYPE_GEOSITE, value = "category-ads-all", action = RoutingRule.ACTION_BLOCK),
            RoutingRule(id = 8, type = RoutingRule.TYPE_PROCESS, value = "com.nonexistent.app", action = RoutingRule.ACTION_PROXY)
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

                            if (transport == "xhttp" || transport == "splithttp") {
                                val json = JSONObject(
                                    XrayConfigGenerator.generate(
                                        profile = profile,
                                        routingMode = mode,
                                        rules = complexRules,
                                        dnsLeakProtection = true,
                                        blockIpv6 = blockIpv6,
                                        serverIp = "203.0.113.10",
                                        hasGeoAssets = true,
                                        effectivePerAppProxy = effectivePerApp
                                    )
                                )
                                assertTrue(json.has("dns"))
                                assertTrue(json.has("inbounds"))
                                assertTrue(json.has("outbounds"))
                                assertTrue(json.has("routing"))

                                val routingRules = json.getJSONObject("routing").getJSONArray("rules")
                                val serializedRules = routingRules.toString()
                                val dnsSerialized = json.getJSONObject("dns").toString()

                                // IP/CIDR entries must NOT pollute DNS domain rules
                                assertFalse("CIDR must not appear in Xray DNS domains", dnsSerialized.contains("185.60.216.0"))
                                assertFalse("IP must not appear in Xray DNS domains", dnsSerialized.contains("8.8.4.4"))

                                val dumpDir = System.getProperty("vlessok.dumpConfigsDir") ?: System.getenv("VLESSOK_DUMP_CONFIGS_DIR")
                                if (!dumpDir.isNullOrBlank()) {
                                    val dir = java.io.File(dumpDir, "xray").apply { mkdirs() }
                                    java.io.File(dir, "xray_${transport}_${security}_${mode}_perapp${effectivePerApp}_ipv6${blockIpv6}.json")
                                        .writeText(json.toString(2))
                                }

                                if (mode == "RULE") {
                                    val allXrayIps = (0 until routingRules.length()).flatMap { idx ->
                                        val arr = routingRules.getJSONObject(idx).optJSONArray("ip")
                                        if (arr != null) (0 until arr.length()).map { arr.getString(it) } else emptyList()
                                    }
                                    assertTrue("Expected 185.60.216.0/22 in Xray IP rules", allXrayIps.contains("185.60.216.0/22"))
                                    assertTrue("Expected 8.8.4.4/32 in Xray IP rules", allXrayIps.contains("8.8.4.4/32"))

                                    // Precedence: BLOCK domain (ads.youtube.com) must come before PROXY domain (youtube.com)
                                    val idxAdsBlock = serializedRules.indexOf("domain:ads.youtube.com")
                                    val idxYtProxy = serializedRules.indexOf("domain:youtube.com")
                                    val idxGeositeYt = serializedRules.indexOf("geosite:youtube")
                                    val idxGeoipRu = serializedRules.indexOf("geoip:ru")
                                    assertTrue(idxAdsBlock in 0 until idxYtProxy)
                                    assertTrue(idxYtProxy in 0 until idxGeositeYt)
                                    assertTrue(idxGeositeYt in 0 until idxGeoipRu)

                                    // Fallback outbound must match effectivePerAppProxy (not phantom uninstalled app rules!)
                                    val lastRule = routingRules.getJSONObject(routingRules.length() - 1)
                                    assertEquals(if (effectivePerApp) "proxy" else "direct", lastRule.getString("outboundTag"))
                                } else {
                                    val lastRule = routingRules.getJSONObject(routingRules.length() - 1)
                                    assertEquals("proxy", lastRule.getString("outboundTag"))
                                }
                            } else {
                                val json = JSONObject(
                                    SingBoxConfigGenerator.generate(
                                        profile = profile,
                                        routingMode = mode,
                                        rules = complexRules,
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

                                val dumpDir = System.getProperty("vlessok.dumpConfigsDir") ?: System.getenv("VLESSOK_DUMP_CONFIGS_DIR")
                                if (!dumpDir.isNullOrBlank()) {
                                    val dir = java.io.File(dumpDir, "singbox").apply { mkdirs() }
                                    java.io.File(dir, "sb_${transport}_${security}_${mode}_perapp${effectivePerApp}_ipv6${blockIpv6}.json")
                                        .writeText(json.toString(2))
                                }

                                val route = json.getJSONObject("route")
                                val routeRulesArr = route.getJSONArray("rules")
                                val routeRulesStr = routeRulesArr.toString()
                                val dnsStr = json.getJSONObject("dns").toString()

                                assertFalse("CIDR must not appear in sing-box DNS domain_suffix", dnsStr.contains("185.60.216.0"))
                                assertFalse("IP must not appear in sing-box DNS domain_suffix", dnsStr.contains("8.8.4.4"))

                                if (mode == "RULE") {
                                    val allSbCidrs = (0 until routeRulesArr.length()).flatMap { idx ->
                                        val arr = routeRulesArr.getJSONObject(idx).optJSONArray("ip_cidr")
                                        if (arr != null) (0 until arr.length()).map { arr.getString(it) } else emptyList()
                                    }
                                    assertTrue("Expected 185.60.216.0/22 in sing-box ip_cidr rules", allSbCidrs.contains("185.60.216.0/22"))
                                    assertTrue("Expected 8.8.4.4/32 in sing-box ip_cidr rules", allSbCidrs.contains("8.8.4.4/32"))

                                    val idxAdsBlock = routeRulesStr.indexOf("ads.youtube.com")
                                    val idxYtProxy = routeRulesStr.indexOf("\"youtube.com\"")
                                    val idxGeositeYt = routeRulesStr.indexOf("geosite-youtube")
                                    val idxGeoipRu = routeRulesStr.indexOf("geoip-ru")
                                    assertTrue(idxAdsBlock in 0 until idxYtProxy)
                                    assertTrue(idxYtProxy in 0 until idxGeositeYt)
                                    assertTrue(idxGeositeYt in 0 until idxGeoipRu)

                                    assertEquals(if (effectivePerApp) "proxy" else "direct", route.getString("final"))
                                } else {
                                    assertEquals("proxy", route.getString("final"))
                                    assertFalse(route.has("rule_set"))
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
                        rules = complexRules,
                        dnsLeakProtection = true,
                        blockIpv6 = true,
                        serverIp = "203.0.113.55",
                        effectivePerAppProxy = false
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
    fun rulesScreen_showsGlobalModeWarningAddsVpnAndOptionalBlockRules() {
        viewModel.setRoutingMode("GLOBAL")
        awaitCondition { viewModel.routingMode.value == "GLOBAL" }

        runBlocking {
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_DOMAIN, "example.org", RoutingRule.ACTION_PROXY)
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

        // Blank rule input disables the Add button
        composeTestRule.onNodeWithTag("add_rule_button").assertIsNotEnabled()

        // GLOBAL mode warning banner is shown and quick-switch button switches to RULE
        composeTestRule.onNodeWithTag("global_mode_rules_warning").assertIsDisplayed()
        composeTestRule.onNodeWithTag("switch_to_rule_mode_button").performClick()
        awaitCondition { viewModel.routingMode.value == "RULE" }

        // Default add routes domain through VPN without extra action selector
        composeTestRule.onNodeWithTag("rule_value_input").performTextInput("claude.ai")
        composeTestRule.onNodeWithTag("add_rule_button").assertIsEnabled().performClick()
        awaitCondition {
            viewModel.routingRules.value.any { it.value == "claude.ai" && it.action == RoutingRule.ACTION_PROXY }
        }

        // Optional Block chip switches add action to ACTION_BLOCK
        composeTestRule.onNodeWithTag("rule_block_toggle").performClick()
        composeTestRule.onNodeWithTag("rule_value_input").performTextInput("ads.example.com")
        composeTestRule.onNodeWithTag("add_rule_button").assertIsEnabled().performClick()
        awaitCondition {
            viewModel.routingRules.value.any { it.value == "ads.example.com" && it.action == RoutingRule.ACTION_BLOCK }
        }
    }

    @Test
    fun geminiPreset_generatesValidDoHAndProxyRulesInBothCores() {
        val geminiRules = com.example.data.RulePresetEngine.resolveRules(
            com.example.data.RulePreset.GEMINI_GOOGLE,
            setOf("com.google.android.apps.bard")
        ).mapIndexed { idx, spec ->
            RoutingRule(id = (idx + 1).toLong(), type = spec.type, value = spec.value, action = spec.action)
        }
        assertTrue(geminiRules.none { it.type == RoutingRule.TYPE_PROCESS })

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
                effectivePerAppProxy = false,
                localDnsIp = "192.168.1.1"
            )
        )
        val xrayDns = xrayJson.getJSONObject("dns").toString()
        val xrayRouting = xrayJson.getJSONObject("routing").getJSONArray("rules")
        assertTrue(xrayDns.contains("domain:robinfrontend-pa.googleapis.com"))
        assertTrue(xrayDns.contains("domain:gemini.google.com"))
        assertTrue(xrayRouting.toString().contains("domain:robinfrontend-pa.googleapis.com"))
        assertEquals("direct", xrayRouting.getJSONObject(xrayRouting.length() - 1).getString("outboundTag"))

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
                effectivePerAppProxy = false,
                localDnsIp = "192.168.1.1"
            )
        )
        val sbDns = sbJson.getJSONObject("dns").toString()
        val sbRoute = sbJson.getJSONObject("route")
        assertTrue(sbDns.contains("robinfrontend-pa.googleapis.com"))
        assertTrue(sbDns.contains("remote-dns"))
        assertTrue(sbRoute.getJSONArray("rules").toString().contains("robinfrontend-pa.googleapis.com"))
        assertEquals("direct", sbRoute.getString("final"))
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
        assertTrue(tgPreset.domains.contains("149.154.160.0/20"))
        assertTrue(tgPreset.domains.contains("91.108.56.0/22"))
        assertTrue(tgPreset.domains.contains("91.108.4.0/22"))

        val tgRules = com.example.data.RulePresetEngine.resolveRules(tgPreset, emptySet()).mapIndexed { idx, spec ->
            RoutingRule(id = (idx + 1).toLong(), type = spec.type, value = spec.value, action = spec.action)
        }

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
                effectivePerAppProxy = false,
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
        assertFalse("Telegram DC CIDR must not be in Xray DNS domains", xrayDns.toString().contains("149.154.160.0"))
        val xrayIps = (0 until xrayRules.length()).flatMap { idx ->
            val arr = xrayRules.getJSONObject(idx).optJSONArray("ip")
            if (arr != null) (0 until arr.length()).map { arr.getString(it) } else emptyList()
        }
        assertTrue("Telegram DC CIDR must be in Xray routing rules", xrayIps.contains("149.154.160.0/20"))
        assertTrue("Telegram DC CIDR 91.108.56.0/22 must be in Xray routing rules", xrayIps.contains("91.108.56.0/22"))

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
                effectivePerAppProxy = false,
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

        // 3) proxy outbound uses hosts-dns and local-dns uses custom localDnsIp
        val sbProxyOut = sbJson.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("hosts-dns", sbProxyOut.getString("domain_resolver"))
        val sbDnsStr = sbJson.getJSONObject("dns").toString()
        assertTrue(sbDnsStr.contains("192.168.1.1"))
        assertFalse("Telegram DC CIDR must not be in sing-box DNS", sbDnsStr.contains("149.154.160.0"))
        val sbCidrs = (0 until sbRules.length()).flatMap { idx ->
            val arr = sbRules.getJSONObject(idx).optJSONArray("ip_cidr")
            if (arr != null) (0 until arr.length()).map { arr.getString(it) } else emptyList()
        }
        assertTrue("Telegram DC CIDR must be in sing-box route rules", sbCidrs.contains("149.154.160.0/20"))
        assertTrue("Telegram DC CIDR 91.108.56.0/22 must be in sing-box route rules", sbCidrs.contains("91.108.56.0/22"))

        val dumpDir = System.getProperty("vlessok.dumpConfigsDir") ?: System.getenv("VLESSOK_DUMP_CONFIGS_DIR")
        if (!dumpDir.isNullOrBlank()) {
            java.io.File(dumpDir, "xray").apply { mkdirs() }
                .resolve("xray_telegram_preset_localdns.json")
                .writeText(xrayJson.toString(2))
            java.io.File(dumpDir, "singbox").apply { mkdirs() }
                .resolve("sb_telegram_preset_localdns.json")
                .writeText(sbJson.toString(2))
        }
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
    fun rulesScreen_filtersByCategoryTabsAndSearchQuery() {
        val insertedRules = runBlocking {
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_PROCESS, "org.telegram.messenger", RoutingRule.ACTION_PROXY)
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_DOMAIN, "youtube.com", RoutingRule.ACTION_PROXY)
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_DOMAIN, "185.60.216.0/22", RoutingRule.ACTION_PROXY)
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_GEOIP, "us", RoutingRule.ACTION_PROXY)
            ruleRepo.getAllRules()
        }
        assertEquals(4, insertedRules.size)

        // Pure helper classification checks
        assertEquals(
            com.example.ui.screens.RuleCategoryFilter.APPS,
            com.example.ui.screens.classifyRuleCategory(insertedRules.first { it.value == "org.telegram.messenger" })
        )
        assertEquals(
            com.example.ui.screens.RuleCategoryFilter.DOMAINS,
            com.example.ui.screens.classifyRuleCategory(insertedRules.first { it.value == "youtube.com" })
        )
        assertEquals(
            com.example.ui.screens.RuleCategoryFilter.IP,
            com.example.ui.screens.classifyRuleCategory(insertedRules.first { it.value == "185.60.216.0/22" })
        )
        assertEquals(
            com.example.ui.screens.RuleCategoryFilter.IP,
            com.example.ui.screens.classifyRuleCategory(insertedRules.first { it.type == RoutingRule.TYPE_GEOIP })
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                RulesScreen(viewModel = viewModel)
            }
        }
        awaitCondition { viewModel.routingRules.value.size == 4 }
        composeTestRule.waitForIdle()

        // Filter by IP tab: CIDR + GEOIP visible, domain & app hidden
        composeTestRule.onNodeWithTag("rules_filter_ip").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("185.60.216.0/22").assertIsDisplayed()
        composeTestRule.onNodeWithText("youtube.com").assertDoesNotExist()
        composeTestRule.onNodeWithText("org.telegram.messenger").assertDoesNotExist()

        // Filter by Apps tab: Telegram package visible, domain hidden
        composeTestRule.onNodeWithTag("rules_filter_apps").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("org.telegram.messenger").assertIsDisplayed()
        composeTestRule.onNodeWithText("185.60.216.0/22").assertDoesNotExist()

        // Open search and type unmatched query -> shows empty filter state and reset button
        composeTestRule.onNodeWithTag("rules_search_toggle").performClick()
        composeTestRule.onNodeWithTag("rules_search_input").performTextInput("nonexistent-host")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("rules_empty_filter_state").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reset_rules_filter_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("youtube.com").assertIsDisplayed()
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
}
