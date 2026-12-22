package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.config.SingBoxConfigGenerator
import com.example.config.XrayConfigGenerator
import com.example.data.AppDatabase
import com.example.data.RoutingRule
import com.example.data.RoutingRuleDao
import com.example.data.RoutingRuleRepository
import com.example.data.RulePreset
import com.example.data.RulePresetEngine
import com.example.data.VlessProfile
import com.example.log.VpnLogger
import com.example.network.LatencyChecker
import com.example.network.SubscriptionFetcher
import com.example.network.TrafficFormatter
import com.example.parser.VlessUrlParser
import kotlinx.coroutines.test.runTest
import java.util.Base64
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

    private lateinit var database: AppDatabase
    private lateinit var ruleRepo: RoutingRuleRepository

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        ruleRepo = RoutingRuleRepository(database.routingRuleDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("vlessok", appName)
    }

    @Test
    fun `upsertRule inserts and updates atomically without duplicates`() = runTest {
        val first = ruleRepo.insertRuleWithNormalization(
            RoutingRule.TYPE_DOMAIN,
            "https://www.YouTube.com/watch?v=1",
            RoutingRule.ACTION_PROXY
        )
        assertEquals(RoutingRuleDao.UpsertResult.INSERTED, first)

        val dup = ruleRepo.insertRuleWithNormalization(
            RoutingRule.TYPE_DOMAIN,
            "youtube.com",
            RoutingRule.ACTION_PROXY
        )
        assertEquals(RoutingRuleDao.UpsertResult.UNCHANGED, dup)

        val updated = ruleRepo.insertRuleWithNormalization(
            RoutingRule.TYPE_DOMAIN,
            "youtube.com",
            RoutingRule.ACTION_DIRECT
        )
        assertEquals(RoutingRuleDao.UpsertResult.UPDATED, updated)

        val stored = database.routingRuleDao().getAllRules()
        assertEquals(1, stored.size)
        assertEquals("youtube.com", stored[0].value)
        assertEquals(RoutingRule.ACTION_DIRECT, stored[0].action)

        assertNull(ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_DOMAIN, "   ", RoutingRule.ACTION_PROXY))
    }

    @Test
    fun `sing-box config in RULE mode switches between direct and per-app proxy and blocks IPv6`() {
        val profile = VlessProfile(
            name = "Test",
            server = "1.2.3.4",
            port = 443,
            uuidEncrypted = "12345678-1234-1234-1234-123456789abc",
            type = "tcp",
            security = "reality",
            sni = "google.com",
            pbkEncrypted = "test_pbk",
            sid = "abcd"
        )
        val appRule = RoutingRule(
            type = RoutingRule.TYPE_PROCESS,
            value = "org.telegram.messenger",
            action = RoutingRule.ACTION_PROXY
        )

        // When no allowed apps are active (effectivePerAppProxy = false), traffic stays direct on local DNS
        val directJson = SingBoxConfigGenerator.generate(
            profile = profile,
            routingMode = "RULE",
            rules = emptyList(),
            dnsLeakProtection = true,
            blockIpv6 = true,
            serverIp = "1.2.3.4",
            effectivePerAppProxy = false
        )
        val directRoot = JSONObject(directJson)
        val directRoute = directRoot.getJSONObject("route")
        assertEquals("direct", directRoute.getString("final"))
        assertFalse(directRoute.has("rule_set"))

        val directRulesJson = directRoute.getJSONArray("rules").toString()
        assertTrue(directRulesJson.contains("probe-in"))
        assertFalse(directRulesJson.contains("package_name"))
        assertTrue(directRulesJson.contains("\"ip_version\":6"))
        assertEquals("local-dns", directRoot.getJSONObject("dns").getString("final"))
        assertEquals("ipv4_only", directRoot.getJSONObject("dns").getString("strategy"))

        // When Per-App allowlist is active (effectivePerAppProxy = true), TUN traffic routes through proxy + remote DoH
        val perAppJson = SingBoxConfigGenerator.generate(
            profile = profile,
            routingMode = "RULE",
            rules = listOf(appRule),
            dnsLeakProtection = true,
            blockIpv6 = true,
            serverIp = "1.2.3.4",
            effectivePerAppProxy = true
        )
        val perAppRoot = JSONObject(perAppJson)
        assertEquals("proxy", perAppRoot.getJSONObject("route").getString("final"))
        assertEquals("remote-dns", perAppRoot.getJSONObject("dns").getString("final"))
    }

    @Test
    fun `sing-box config respects disabled dnsLeakProtection and blockIpv6`() {
        val profile = VlessProfile(
            name = "Test",
            server = "1.2.3.4",
            port = 443,
            uuidEncrypted = "12345678-1234-1234-1234-123456789abc",
            type = "tcp",
            security = "reality",
            sni = "google.com",
            pbkEncrypted = "test_pbk",
            sid = "abcd"
        )

        val configJson = SingBoxConfigGenerator.generate(
            profile = profile,
            routingMode = "GLOBAL",
            rules = emptyList(),
            dnsLeakProtection = false,
            blockIpv6 = false
        )

        val root = JSONObject(configJson)
        val dns = root.getJSONObject("dns")
        assertEquals("local-dns", dns.getString("final"))
        assertEquals("prefer_ipv4", dns.getString("strategy"))
        assertEquals("proxy", root.getJSONObject("route").getString("final"))
    }

    @Test
    fun `VlessUrlParser validates errors and parses IPv6 ws profile`() {
        val badResult = VlessUrlParser.parseWithResult("http://invalid")
        assertTrue(badResult is VlessUrlParser.ParseResult.Error)

        val wsUrl = "vless://12345678-1234-1234-1234-123456789abc@[2001:db8::1]:8443?type=ws&security=tls&sni=cdn.example.com&host=cdn.example.com&path=%2Fws&alpn=h2,http/1.1&allowInsecure=1#My%20Server"
        val res = VlessUrlParser.parseWithResult(wsUrl)
        assertTrue(res is VlessUrlParser.ParseResult.Success)
        val profile = (res as VlessUrlParser.ParseResult.Success).profile
        assertEquals("2001:db8::1", profile.server)
        assertEquals(8443, profile.port)
        assertEquals("ws", profile.type)
        assertEquals("tls", profile.security)
        assertEquals("/ws", profile.path)
        assertEquals("h2,http/1.1", profile.alpn)
        assertTrue(profile.allowInsecure)
        assertEquals("My Server", profile.name)
        assertEquals("12345678-1234-1234-1234-123456789abc", profile.uuid)
    }

    @Test
    fun `VlessUrlParser and XrayConfigGenerator handle KZ-XHTTP Reality config`() {
        val kzUrl = "vless://a5b4793b-eaed-4687-8b24-ee5e82ecab89@170.168.100.100:443?mode=auto&path=%2Fb6e399bad2da&security=reality&encryption=none&pbk=tjB9HTTbl3MdhSDhYfdto9MPDILiCSLV2rESi1L5qE0&fp=chrome&type=xhttp&sni=dl.google.com&sid=9694e007769b9ab0#KZ-XHTTP"
        val res = VlessUrlParser.parseWithResult(kzUrl)
        assertTrue(res is VlessUrlParser.ParseResult.Success)

        val profile = (res as VlessUrlParser.ParseResult.Success).profile
        assertEquals("KZ-XHTTP", profile.name)
        assertEquals("170.168.100.100", profile.server)
        assertEquals(443, profile.port)
        assertEquals("a5b4793b-eaed-4687-8b24-ee5e82ecab89", profile.uuid)
        assertEquals("xhttp", profile.type)
        assertEquals("reality", profile.security)
        assertEquals("/b6e399bad2da", profile.path)
        assertEquals("auto", profile.xhttpMode)
        assertEquals("dl.google.com", profile.sni)
        assertEquals("chrome", profile.fp)
        assertEquals("tjB9HTTbl3MdhSDhYfdto9MPDILiCSLV2rESi1L5qE0", profile.pbk)
        assertEquals("9694e007769b9ab0", profile.sid)

        val rules = listOf(
            RoutingRule(type = RoutingRule.TYPE_PROCESS, value = "com.google.android.youtube", action = RoutingRule.ACTION_PROXY)
        )

        val ruleDirectJson = XrayConfigGenerator.generate(
            profile = profile,
            routingMode = "RULE",
            rules = emptyList(),
            dnsLeakProtection = true,
            blockIpv6 = true,
            serverIp = "170.168.100.100",
            hasGeoAssets = false,
            effectivePerAppProxy = false
        )
        val ruleRoot = JSONObject(ruleDirectJson)
        val inbounds = ruleRoot.getJSONArray("inbounds")
        assertEquals("socks-in", inbounds.getJSONObject(0).getString("tag"))
        assertEquals(20808, inbounds.getJSONObject(0).getInt("port"))
        assertEquals("probe-in", inbounds.getJSONObject(1).getString("tag"))
        assertEquals(20809, inbounds.getJSONObject(1).getInt("port"))

        val outbounds = ruleRoot.getJSONArray("outbounds")
        assertEquals("direct", outbounds.getJSONObject(0).getString("tag"))
        val proxyOutbound = outbounds.getJSONObject(1)
        assertEquals("proxy", proxyOutbound.getString("tag"))
        assertEquals("vless", proxyOutbound.getString("protocol"))
        val user = proxyOutbound.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0).getJSONArray("users").getJSONObject(0)
        assertFalse(user.has("flow"))

        val stream = proxyOutbound.getJSONObject("streamSettings")
        assertEquals("xhttp", stream.getString("network"))
        assertEquals("reality", stream.getString("security"))
        assertEquals("/b6e399bad2da", stream.getJSONObject("xhttpSettings").getString("path"))
        assertEquals("auto", stream.getJSONObject("xhttpSettings").getString("mode"))
        assertEquals("dl.google.com", stream.getJSONObject("realitySettings").getString("serverName"))
        assertEquals("9694e007769b9ab0", stream.getJSONObject("realitySettings").getString("shortId"))

        val routingRules = ruleRoot.getJSONObject("routing").getJSONArray("rules")
        val hasIpv6Block = (0 until routingRules.length()).any { i ->
            val ipArr = routingRules.getJSONObject(i).optJSONArray("ip")
            ipArr != null && (0 until ipArr.length()).any { j -> ipArr.getString(j) == "::/0" } &&
                routingRules.getJSONObject(i).optString("outboundTag") == "block"
        }
        assertTrue(hasIpv6Block)
        assertEquals("direct", routingRules.getJSONObject(routingRules.length() - 1).getString("outboundTag"))

        val perAppConfigJson = XrayConfigGenerator.generate(
            profile = profile,
            routingMode = "RULE",
            rules = rules,
            dnsLeakProtection = true,
            blockIpv6 = true,
            serverIp = "170.168.100.100",
            hasGeoAssets = false,
            effectivePerAppProxy = true
        )
        val perAppRoot = JSONObject(perAppConfigJson)
        assertEquals("proxy", perAppRoot.getJSONArray("outbounds").getJSONObject(0).getString("tag"))
        val perAppRules = perAppRoot.getJSONObject("routing").getJSONArray("rules")
        assertEquals("proxy", perAppRules.getJSONObject(perAppRules.length() - 1).getString("outboundTag"))

        val globalConfigJson = XrayConfigGenerator.generate(
            profile = profile,
            routingMode = "GLOBAL",
            rules = rules,
            dnsLeakProtection = true,
            blockIpv6 = true,
            serverIp = "170.168.100.100",
            hasGeoAssets = false
        )
        val globalRoot = JSONObject(globalConfigJson)
        val globalOutbounds = globalRoot.getJSONArray("outbounds")
        assertEquals("proxy", globalOutbounds.getJSONObject(0).getString("tag"))
        val globalRules = globalRoot.getJSONObject("routing").getJSONArray("rules")
        assertEquals("proxy", globalRules.getJSONObject(globalRules.length() - 1).getString("outboundTag"))
    }

    @Test
    fun `VlessUrlParser parseMultiple and toUrl round-trip handle multi-link and Base64`() {
        val kzUrl = "vless://a5b4793b-eaed-4687-8b24-ee5e82ecab89@170.168.100.100:443?mode=auto&path=%2Fb6e399bad2da&security=reality&encryption=none&pbk=tjB9HTTbl3MdhSDhYfdto9MPDILiCSLV2rESi1L5qE0&fp=chrome&type=xhttp&sni=dl.google.com&sid=9694e007769b9ab0#KZ-XHTTP"
        val tcpUrl = "vless://12345678-1234-1234-1234-123456789abc@example.com:443?type=tcp&security=tls&sni=example.com#TLS-Node"

        // Multi-line plain text with comment + bad line
        val batchRes = VlessUrlParser.parseMultiple("# comment\n$kzUrl\n\nbad://line\n$tcpUrl")
        assertEquals(2, batchRes.profiles.size)
        assertEquals(1, batchRes.errorCount)

        // Base64 encoded payload (unpadded URL-safe / standard)
        val b64 = Base64.getEncoder().withoutPadding().encodeToString("$kzUrl\n$tcpUrl".toByteArray())
        val b64Res = VlessUrlParser.parseMultiple(b64)
        assertEquals(2, b64Res.profiles.size)
        assertEquals(0, b64Res.errorCount)

        // Round-trip serialization via toUrl()
        val serialized = VlessUrlParser.toUrl(b64Res.profiles[0])
        val reparsed = VlessUrlParser.parse(serialized)
        assertNotNull(reparsed)
        assertEquals("KZ-XHTTP", reparsed!!.name)
        assertEquals("170.168.100.100", reparsed.server)
        assertEquals(443, reparsed.port)
        assertEquals("xhttp", reparsed.type)
        assertEquals("auto", reparsed.xhttpMode)
        assertEquals("/b6e399bad2da", reparsed.path)
        assertEquals("dl.google.com", reparsed.sni)
        assertEquals("9694e007769b9ab0", reparsed.sid)
    }

    @Test
    fun `SubscriptionFetcher, LatencyChecker trace, and TrafficFormatter work reliably`() = runTest {
        assertTrue(SubscriptionFetcher.isSubscriptionUrl("https://sub.example.com/list"))
        assertFalse(SubscriptionFetcher.isSubscriptionUrl("vless://1234@1.1.1.1:443"))
        val badFetch = SubscriptionFetcher.fetch("ftp://invalid")
        assertTrue(badFetch is SubscriptionFetcher.FetchResult.Error)

        val trace = "fl=12f34\nh=1.1.1.1\nip=185.22.11.10\nloc=KZ\ntls=off\n"
        val info = LatencyChecker.parseCloudflareTrace(trace)
        assertNotNull(info)
        assertEquals("185.22.11.10", info!!.ip)
        assertEquals("KZ", info.countryCode)
        assertNull(LatencyChecker.parseCloudflareTrace("no ip here"))

        assertEquals("512 Б", TrafficFormatter.formatBytes(512))
        assertEquals("2.0 КБ", TrafficFormatter.formatBytes(2048))
        assertEquals("1.50 МБ/с", TrafficFormatter.formatSpeed(1572864))
        assertEquals("01:05", TrafficFormatter.formatDuration(65_000L))
        assertEquals("01:01:05", TrafficFormatter.formatDuration(3665_000L))
    }

    @Test
    fun `Quick Settings VlessTileService is registered in manifest`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tileComponent = android.content.ComponentName(context, com.example.vpn.VlessTileService::class.java)
        val serviceInfo = context.packageManager.getServiceInfo(tileComponent, 0)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", serviceInfo.permission)
        assertTrue(serviceInfo.exported)
    }

    @Test
    fun `RulePresetEngine resolves installed Per-App rules and cleans up legacy non-app rules`() = runTest {
        val installed = setOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "com.discord"
        )
        val ytSpecs = RulePresetEngine.resolveRules(RulePreset.YOUTUBE, installed)
        assertEquals(
            setOf("com.google.android.youtube", "app.revanced.android.youtube"),
            ytSpecs.map { it.value }.toSet()
        )
        assertTrue(ytSpecs.all { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY })

        assertFalse(RulePresetEngine.isActive(RulePreset.YOUTUBE, emptyList()))

        for (spec in ytSpecs) {
            ruleRepo.insertRuleWithNormalization(spec.type, spec.value, spec.action)
        }
        // Simulate legacy domain & block rules from older app versions
        ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_DOMAIN, "youtube.com", RoutingRule.ACTION_PROXY)
        ruleRepo.insertRuleWithNormalization(RoutingRule.TYPE_GEOSITE, "category-ads-all", RoutingRule.ACTION_BLOCK)

        // Startup cleanup purges non-app rules while keeping TYPE_PROCESS PROXY rules intact
        ruleRepo.cleanupLegacyNonAppRules()

        val storedAfterCleanup = database.routingRuleDao().getAllRules()
        assertEquals(2, storedAfterCleanup.size)
        assertTrue(storedAfterCleanup.all { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY })
        assertTrue(RulePresetEngine.isActive(RulePreset.YOUTUBE, storedAfterCleanup))
        assertFalse(RulePresetEngine.isActive(RulePreset.DISCORD, storedAfterCleanup))
        assertFalse(RulePresetEngine.isActive(RulePreset.GEMINI_GOOGLE, storedAfterCleanup))

        // Toggle off deletes only matching app rules for the preset
        val toDelete = storedAfterCleanup.filter { RulePresetEngine.matchesPresetRule(RulePreset.YOUTUBE, it) }
        for (rule in toDelete) {
            ruleRepo.deleteRule(rule)
        }
        val storedAfterOff = database.routingRuleDao().getAllRules()
        assertFalse(RulePresetEngine.isActive(RulePreset.YOUTUBE, storedAfterOff))
        assertTrue(storedAfterOff.isEmpty())

        // When ChatGPT app is NOT installed on device, AI_SERVICES returns empty list
        val aiSpecs = RulePresetEngine.resolveRules(RulePreset.AI_SERVICES, installed)
        assertTrue(aiSpecs.isEmpty())
    }

    @Test
    fun `VpnLogger persists logs, redacts secrets, and exports diagnostic file`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VpnLogger.clear()
        VpnLogger.init(context)
        VpnLogger.logAction("Тест", "Проверка записи действия в файл")
        VpnLogger.logCrashTrace("java.lang.RuntimeException: boom")

        val reportFile = VpnLogger.exportDiagnosticReportFile(
            context = context,
            diagnosticSections = listOf(
                "JSON" to """{"uuid":"a5b4793b-eaed-4687-8b24-ee5e82ecab89","public_key":"tjB9HTTbl3MdhSDhYfdto9MPDILiCSLV2rESi1L5qE0"}"""
            )
        )
        assertTrue(reportFile.exists())
        val content = reportFile.readText()
        assertTrue(content.contains("Проверка записи действия в файл"))
        assertTrue(content.contains("FATAL CRASH TRACE"))
        assertFalse(content.contains("a5b4793b-eaed-4687-8b24-ee5e82ecab89"))
        assertFalse(content.contains("tjB9HTTbl3MdhSDhYfdto9MPDILiCSLV2rESi1L5qE0"))
        assertTrue(content.contains("a5b4****ab89"))
        assertTrue(content.contains("tjB9****5qE0"))
    }

    @Test
    fun `LatencyChecker parses ip-api line and plain IP responses`() {
        val ipApi = LatencyChecker.parseIpApiLineResponse("170.168.100.100\nKZ\n")
        assertNotNull(ipApi)
        assertEquals("170.168.100.100", ipApi!!.ip)
        assertEquals("KZ", ipApi.countryCode)

        val chunkedIpApi = LatencyChecker.parseIpApiLineResponse("12\r\n170.168.100.100\r\nKZ\r\n0\r\n")
        assertNotNull(chunkedIpApi)
        assertEquals("170.168.100.100", chunkedIpApi!!.ip)
        assertEquals("KZ", chunkedIpApi.countryCode)

        val plain = LatencyChecker.parsePlainIpResponse("185.44.10.2\n")
        assertNotNull(plain)
        assertEquals("185.44.10.2", plain!!.ip)
        assertEquals("", plain.countryCode)

        assertNull(LatencyChecker.parsePlainIpResponse("<html>301 Moved</html>"))
    }

    @Test
    fun `MainActivity launcher intent resolves and launcher icons inflate`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNotNull(context.getDrawable(R.mipmap.ic_launcher))
        assertNotNull(context.getDrawable(R.mipmap.ic_launcher_round))
        assertNotNull(context.getDrawable(R.drawable.ic_launcher_background))
        assertNotNull(context.getDrawable(R.drawable.ic_launcher_foreground))

        val launchIntent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            setPackage(context.packageName)
        }
        val resolved = context.packageManager.queryIntentActivities(launchIntent, 0)
        assertTrue(
            "Expected MainActivity to be resolvable as LAUNCHER activity",
            resolved.any { it.activityInfo.name == MainActivity::class.java.name }
        )
    }
}
