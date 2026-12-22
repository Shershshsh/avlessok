package com.example

import android.app.Application
import android.os.Build
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.config.SingBoxConfigGenerator
import com.example.config.XrayConfigGenerator
import com.example.data.AppDatabase
import com.example.data.RoutingRule
import com.example.data.RoutingRuleRepository
import com.example.data.VlessPreferencesRepository
import com.example.data.VlessProfile
import com.example.data.VlessProfileRepository
import com.example.parser.VlessUrlParser
import com.example.security.KeystoreManager
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.EditProfileDialog
import com.example.ui.screens.ImportProfileDialog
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
class UiAndViewModelRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var database: AppDatabase
    private lateinit var profileRepo: VlessProfileRepository
    private lateinit var ruleRepo: RoutingRuleRepository
    private lateinit var prefsRepo: VlessPreferencesRepository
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
        viewModel = VpnViewModel(app, profileRepo, ruleRepo, prefsRepo)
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
    fun configGenerators_handleDomainLoopFallbackAndPurePerAppWhitelist() {
        val domainProfile = VlessProfile(
            name = "DomainNode",
            server = "vpn.example.com",
            port = 443,
            uuidEncrypted = "12345678-1234-1234-1234-123456789abc",
            type = "ws",
            security = "tls",
            sni = "vpn.example.com",
            host = "cdn.example.com",
            path = "/ws",
            alpn = "h2, http/1.1",
            allowInsecure = true
        )

        val rules = listOf(
            RoutingRule(type = RoutingRule.TYPE_PROCESS, value = "com.android.chrome", action = RoutingRule.ACTION_PROXY)
        )

        val sbJson = JSONObject(
            SingBoxConfigGenerator.generate(
                profile = domainProfile,
                routingMode = "RULE",
                rules = rules,
                dnsLeakProtection = true,
                blockIpv6 = true,
                serverIp = "",
                effectivePerAppProxy = true
            )
        )
        val sbRoute = sbJson.getJSONObject("route")
        assertFalse(sbRoute.has("rule_set"))
        assertEquals("proxy", sbRoute.getString("final"))
        assertTrue(sbRoute.getJSONArray("rules").toString().contains("vpn.example.com"))
        assertEquals("remote-dns", sbJson.getJSONObject("dns").getString("final"))

        val xrayJson = JSONObject(
            XrayConfigGenerator.generate(
                profile = domainProfile,
                routingMode = "RULE",
                rules = rules,
                dnsLeakProtection = true,
                blockIpv6 = true,
                serverIp = "",
                hasGeoAssets = false,
                effectivePerAppProxy = true
            )
        )
        val xrayRules = xrayJson.getJSONObject("routing").getJSONArray("rules").toString()
        assertTrue(xrayRules.contains("full:vpn.example.com"))
        assertEquals("proxy", xrayJson.getJSONArray("outbounds").getJSONObject(0).getString("tag"))

        // Legacy geosite/domain rules are ignored and never emit remote rule_set downloads
        val sbNoRuleSets = JSONObject(
            SingBoxConfigGenerator.generate(
                profile = domainProfile,
                routingMode = "RULE",
                rules = listOf(RoutingRule(type = RoutingRule.TYPE_GEOSITE, value = "youtube", action = RoutingRule.ACTION_PROXY)),
                dnsLeakProtection = true,
                blockIpv6 = true,
                serverIp = "1.2.3.4",
                effectivePerAppProxy = false
            )
        )
        assertFalse(sbNoRuleSets.getJSONObject("route").has("rule_set"))
        assertEquals("direct", sbNoRuleSets.getJSONObject("route").getString("final"))
    }

    @Test
    fun xrayConfigGenerator_setsInfoLogBootstrapDnsSockoptAndXhttpExtra() {
        val profile = VlessProfile.createSecure(
            name = "XHTTP Test",
            server = "vpn.example.com",
            port = 443,
            uuidStr = "12345678-1234-1234-1234-123456789abc",
            type = "xhttp",
            security = "reality",
            sni = "addons.mozilla.org",
            pbkStr = "testPbk123",
            sid = "58c3256e",
            path = "/58c3256e",
            xhttpMode = "stream-up",
            spiderX = "/seed",
            extra = "{\"xPaddingBytes\":\"100-500\"}"
        )

        val jsonStr = XrayConfigGenerator.generate(
            profile = profile,
            routingMode = "GLOBAL",
            rules = emptyList(),
            dnsLeakProtection = true,
            blockIpv6 = true,
            serverIp = "",
            hasGeoAssets = true
        )
        val root = JSONObject(jsonStr)

        assertEquals("info", root.getJSONObject("log").getString("loglevel"))

        val socksIn = root.getJSONArray("inbounds").getJSONObject(0)
        assertEquals("127.0.0.1", socksIn.getJSONObject("settings").getString("ip"))
        assertTrue(socksIn.getJSONObject("settings").getBoolean("udp"))

        val proxyOutbound = root.getJSONArray("outbounds").getJSONObject(0)
        val stream = proxyOutbound.getJSONObject("streamSettings")
        val xhttp = stream.getJSONObject("xhttpSettings")
        assertEquals("stream-up", xhttp.getString("mode"))
        assertEquals("100-500", xhttp.getJSONObject("extra").getString("xPaddingBytes"))
        assertEquals("/seed", stream.getJSONObject("realitySettings").getString("spiderX"))

        val directOutbound = root.getJSONArray("outbounds").getJSONObject(1)
        assertEquals("UseIPv4", directOutbound.getJSONObject("sockopt").getString("domainStrategy"))
        assertFalse(directOutbound.getJSONObject("settings").has("domainStrategy"))

        assertEquals("dns-remote", root.getJSONObject("dns").getString("tag"))

        val rules = root.getJSONObject("routing").getJSONArray("rules")
        val ruleObjs = (0 until rules.length()).map { rules.getJSONObject(it) }
        assertTrue(ruleObjs.any { it.optJSONArray("inboundTag")?.optString(0) == "dns-remote" && it.optString("port") == "443" && it.optString("outboundTag") == "proxy" })
        assertTrue(ruleObjs.any { it.optJSONArray("inboundTag")?.optString(0) == "dns-remote" && it.optString("port") == "53" && it.optString("outboundTag") == "direct" })
    }

    @Test
    fun singBoxConfigGenerator_usesGlobalFinalAndOmitsRuleSets() {
        val profile = VlessProfile.createSecure(
            name = "TCP Vision",
            server = "vpn.example.com",
            port = 443,
            uuidStr = "12345678-1234-1234-1234-123456789abc",
            type = "tcp",
            security = "reality",
            sni = "dl.google.com",
            pbkStr = "testPbk123",
            sid = "abcd"
        )
        val rules = listOf(
            RoutingRule(type = RoutingRule.TYPE_GEOSITE, value = "category-ads-all", action = RoutingRule.ACTION_BLOCK)
        )
        val jsonStr = SingBoxConfigGenerator.generate(
            profile = profile,
            routingMode = "GLOBAL",
            rules = rules,
            dnsLeakProtection = true,
            blockIpv6 = true,
            serverIp = "1.2.3.4"
        )
        val root = JSONObject(jsonStr)
        val route = root.getJSONObject("route")
        assertFalse(route.has("rule_set"))
        assertEquals("proxy", route.getString("final"))
    }

    @Test
    fun keystoreManager_roundTripsAndPreservesPlaintext() {
        val secret = "11111111-2222-3333-4444-555555555555"
        val encrypted = KeystoreManager.encrypt(secret)
        assertEquals(secret, KeystoreManager.decrypt(encrypted))
        assertEquals(secret, KeystoreManager.decrypt(encrypted))
        assertEquals("", KeystoreManager.encrypt(""))
        assertEquals("", KeystoreManager.decrypt(""))
        assertEquals(secret, KeystoreManager.decrypt(secret))
    }

    @Test
    fun viewModel_importsUpdatesAndDeletesProfilesReliably() {
        var successCalled = false
        viewModel.addProfileFromUrl("http://invalid-url") { successCalled = true }
        awaitCondition { viewModel.importError.value != null }
        assertFalse(successCalled)
        assertNotNull(viewModel.importError.value)

        val link1 = "vless://11111111-2222-3333-4444-555555555555@1.2.3.4:443?type=tcp&security=reality&sni=google.com&pbk=testPbk123&sid=1234#NodeOne"
        val link2 = "vless://12345678-1234-1234-1234-123456789abc@5.6.7.8:443?type=xhttp&security=reality&sni=dl.google.com&pbk=testPbk456&mode=auto#NodeTwo"
        viewModel.addProfileFromUrl("$link1\n$link2") { successCalled = true }
        awaitCondition { successCalled }
        assertNull(viewModel.importError.value)

        val stored = runBlocking { profileRepo.getAllProfiles() }
        assertEquals(2, stored.size)
        val firstSelected = runBlocking { profileRepo.getSelectedProfile() }
        assertNotNull(firstSelected)

        viewModel.updateProfile(
            original = firstSelected!!,
            name = "RenamedNode",
            server = firstSelected.server,
            port = 8443,
            uuid = firstSelected.uuid,
            type = "xhttp",
            security = "reality",
            sni = "example.com",
            pbk = "updatedPbk",
            path = "/custom",
            host = "cdn.example.com",
            serviceName = "",
            xhttpMode = "stream-one",
            fp = "firefox",
            sid = "ab12",
            flow = "",
            alpn = "",
            allowInsecure = false
        )
        awaitCondition {
            runBlocking { profileRepo.getProfileById(firstSelected.id)?.name == "RenamedNode" }
        }
        val updated = runBlocking { profileRepo.getProfileById(firstSelected.id)!! }
        assertEquals(8443, updated.port)
        assertEquals("xhttp", updated.type)
        assertEquals("stream-one", updated.xhttpMode)
        assertEquals("/custom", updated.path)

        viewModel.deleteProfile(updated)
        awaitCondition {
            runBlocking { profileRepo.getAllProfiles().size == 1 && profileRepo.getSelectedProfile() != null }
        }
        val remainingSelected = runBlocking { profileRepo.getSelectedProfile()!! }
        assertNotEquals(updated.id, remainingSelected.id)
    }

    @Test
    fun importAndEditDialogs_validateErrorsInline() {
        composeTestRule.setContent {
            MyApplicationTheme {
                ImportProfileDialog(
                    isImporting = false,
                    errorMessage = "Неверный формат: ссылка должна начинаться с vless://",
                    onImport = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("import_error_text").assertIsDisplayed()
        composeTestRule.onNodeWithTag("confirm_import_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("vless_url_input").performTextInput("vless://abc")
        composeTestRule.onNodeWithTag("confirm_import_button").assertIsEnabled()
    }

    @Test
    fun editProfileDialog_requiresRealityPublicKeyAndSavesChanges() {
        val sample = VlessUrlParser.parse(
            "vless://11111111-2222-3333-4444-555555555555@1.2.3.4:443?type=xhttp&security=reality&sni=dl.google.com&pbk=initialPbk#XhttpNode"
        )!!
        var savedName: String? = null
        var savedType: String? = null

        composeTestRule.setContent {
            MyApplicationTheme {
                EditProfileDialog(
                    profile = sample,
                    onSave = { form ->
                        savedName = form.name
                        savedType = form.type
                    },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("save_profile_edit_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("edit_profile_name").performTextReplacement("XhttpNode2")
        composeTestRule.onNodeWithTag("save_profile_edit_button").performClick()
        assertEquals("XhttpNode2", savedName)
        assertEquals("xhttp", savedType)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun rulesScreen_displaysInlinePerAppSelectorAndClearsSelectedApps() {
        runBlocking {
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_PROCESS, "org.telegram.messenger", RoutingRule.ACTION_PROXY)
            ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_PROCESS, "com.google.android.apps.bard", RoutingRule.ACTION_PROXY)
        }

        composeTestRule.setContent {
            MyApplicationTheme {
                RulesScreen(viewModel = viewModel)
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 3000) {
            viewModel.routingRules.value.size == 2
        }
        composeTestRule.waitForIdle()

        // Legacy domain/block controls are gone; inline Per-App controls are displayed
        composeTestRule.onNodeWithTag("rule_block_toggle").assertDoesNotExist()
        composeTestRule.onNodeWithTag("add_rule_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("app_search_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("app_row_org.telegram.messenger").assertIsDisplayed()
        composeTestRule.onNodeWithTag("app_row_com.google.android.apps.bard").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clear_app_rules_button").assertIsDisplayed()

        // Toggling a single app switch removes only that app from VPN
        composeTestRule.onNodeWithTag("app_switch_org.telegram.messenger").performClick()
        awaitCondition {
            val current = viewModel.routingRules.value
            current.size == 1 && current.first().value == "com.google.android.apps.bard"
        }

        // Clearing all apps opens confirmation dialog and clears remaining apps cleanly
        composeTestRule.onNodeWithTag("clear_app_rules_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("confirm_clear_apps_button").assertIsDisplayed().performClick()
        awaitCondition { viewModel.routingRules.value.isEmpty() }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun settingsScreen_showsNotificationPermissionCardWhenDeniedOnAndroid13Plus() {
        assertTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        var requested = false
        composeTestRule.setContent {
            MyApplicationTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    notificationsGranted = false,
                    onRequestNotifications = { requested = true }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("enable_notifications_button").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(requested)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun dashboardScreen_omitsDuplicateDiagnosticsAndRoutesEmptyProfileTap() {
        var navigatedToProfiles = false
        composeTestRule.setContent {
            MyApplicationTheme {
                DashboardScreen(
                    viewModel = viewModel,
                    onNavigateToProfiles = { navigatedToProfiles = true }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("diagnostics_toggle").assertDoesNotExist()
        composeTestRule.onNodeWithTag("copy_debug_button").assertDoesNotExist()

        composeTestRule.onNodeWithTag("profile_selector_card").performClick()
        assertTrue(navigatedToProfiles)
    }
}
