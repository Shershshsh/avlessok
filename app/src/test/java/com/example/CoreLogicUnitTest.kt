package com.example

import com.example.data.RoutingRule
import com.example.data.VlessProfile
import com.example.log.VpnLogger
import com.example.network.LatencyChecker
import com.example.network.TrafficFormatter
import com.example.parser.VlessUrlParser
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CoreLogicUnitTest {

    @Before
    fun resetLogger() {
        VpnLogger.clear()
    }

    @Test
    fun routingRule_normalizeHandlesUrlsPortsTrailingDotsAndPrefixes() {
        assertEquals(
            "youtube.com",
            RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "https://www.YouTube.com?v=123/path#frag")
        )
        assertEquals(
            "google.com",
            RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "  WWW.Google.COM.  ")
        )
        assertEquals(
            "category-ads-all",
            RoutingRule.normalize(RoutingRule.TYPE_GEOSITE, "geosite:Category-Ads-All ")
        )
        assertEquals(
            "ru",
            RoutingRule.normalize(RoutingRule.TYPE_GEOIP, "GEOIP:ru")
        )
        // Package names must preserve exact case
        assertEquals(
            "com.WhatsApp.Beta",
            RoutingRule.normalize(RoutingRule.TYPE_PROCESS, "  com.WhatsApp.Beta  ")
        )
        assertEquals(
            "",
            RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "   ")
        )
    }

    @Test
    fun vlessUrlParser_validatesUuidsAndRejectsMalformedLinks() {
        assertTrue(VlessUrlParser.isValidUuid("11111111-2222-3333-4444-555555555555"))
        assertTrue(VlessUrlParser.isValidUuid("custom-short-id"))
        assertFalse(VlessUrlParser.isValidUuid(""))
        assertFalse(VlessUrlParser.isValidUuid("bad uuid with spaces"))
        assertFalse(VlessUrlParser.isValidUuid("zzzzzzzz-zzzz-zzzz-zzzz-zzzzzzzzzzzz"))

        assertTrue(VlessUrlParser.parseWithResult("") is VlessUrlParser.ParseResult.Error)
        assertTrue(VlessUrlParser.parseWithResult("vmess://abc@1.1.1.1:443") is VlessUrlParser.ParseResult.Error)
        assertTrue(VlessUrlParser.parseWithResult("vless://1.1.1.1:443") is VlessUrlParser.ParseResult.Error)
        assertTrue(VlessUrlParser.parseWithResult("vless://11111111-2222-3333-4444-555555555555@[2001:db8::1:443") is VlessUrlParser.ParseResult.Error)
        assertTrue(VlessUrlParser.parseWithResult("vless://11111111-2222-3333-4444-555555555555@1.1.1.1:99999") is VlessUrlParser.ParseResult.Error)

        // Reality requires non-empty pbk
        val missingPbk = VlessUrlParser.parseWithResult(
            "vless://11111111-2222-3333-4444-555555555555@1.1.1.1:443?type=tcp&security=reality&sni=google.com"
        )
        assertTrue(missingPbk is VlessUrlParser.ParseResult.Error)
    }

    @Test
    fun vlessUrlParser_roundTripsGrpcAndHttpUpgradeProfiles() {
        val grpcUrl = "vless://12345678-1234-1234-1234-123456789abc@grpc.example.com:8443?type=grpc&security=tls&sni=grpc.example.com&serviceName=tun-svc&fp=firefox&alpn=h2#gRPC%20Node"
        val grpcProfile = VlessUrlParser.parse(grpcUrl)
        assertNotNull(grpcProfile)
        assertEquals("grpc", grpcProfile!!.type)
        assertEquals("tun-svc", grpcProfile.serviceName)
        assertEquals("firefox", grpcProfile.fp)
        assertEquals("h2", grpcProfile.alpn)

        val reparsedGrpc = VlessUrlParser.parse(VlessUrlParser.toUrl(grpcProfile))
        assertNotNull(reparsedGrpc)
        assertEquals(grpcProfile.serviceName, reparsedGrpc!!.serviceName)
        assertEquals(grpcProfile.name, reparsedGrpc.name)

        val httpUpgradeUrl = "vless://12345678-1234-1234-1234-123456789abc@hu.example.com:80?type=httpupgrade&security=none&host=cdn.hu.example.com&path=%2Fupgrade#HU"
        val huProfile = VlessUrlParser.parse(httpUpgradeUrl)
        assertNotNull(huProfile)
        assertEquals("httpupgrade", huProfile!!.type)
        assertEquals("cdn.hu.example.com", huProfile.host)
        assertEquals("/upgrade", huProfile.path)

        val reparsedHu = VlessUrlParser.parse(VlessUrlParser.toUrl(huProfile))
        assertNotNull(reparsedHu)
        assertEquals("cdn.hu.example.com", reparsedHu!!.host)
        assertEquals("/upgrade", reparsedHu.path)
    }

    @Test
    fun vlessUrlParser_handlesIpv6AndFuzzInputsGracefully() {
        val ipv6Url = "vless://12345678-1234-1234-1234-123456789abc@[2001:db8::1]:443?type=tcp&security=tls&sni=ipv6.example.com#IPv6Node"
        val ipv6Profile = VlessUrlParser.parse(ipv6Url)
        assertNotNull(ipv6Profile)
        assertEquals("2001:db8::1", ipv6Profile!!.server)
        assertEquals(443, ipv6Profile.port)

        val fuzzSamples = listOf(
            "vless://",
            "vless://@:443",
            "vless://uuid@",
            "vless://uuid@host:0",
            "vless://uuid@host:-1",
            "vless://uuid@host:abc",
            "vless://uuid@[::1",
            "vless://uuid@host:443?type=xhttp&security=reality&pbk=",
            "not a url at all \u0000\n\r"
        )
        fuzzSamples.forEach { bad ->
            assertNull("Expected null for malformed input: $bad", VlessUrlParser.parse(bad))
        }
    }

    @Test
    fun latencyChecker_validatesIpAddressesAndTracePayload() {
        assertTrue(LatencyChecker.looksLikeIp("1.1.1.1"))
        assertTrue(LatencyChecker.looksLikeIp("255.255.0.1"))
        assertTrue(LatencyChecker.looksLikeIp("2a00:1450:4001:828::200e"))

        assertFalse(LatencyChecker.looksLikeIp("999.1.1.1"))
        assertFalse(LatencyChecker.looksLikeIp("1.2.3"))
        assertFalse(LatencyChecker.looksLikeIp("vpn.example.com"))
        assertFalse(LatencyChecker.looksLikeIp(":"))

        assertNull(LatencyChecker.parseCloudflareTrace("ip=not_an_ip\nloc=US"))
    }

    @Test
    fun trafficFormatter_formatsUnitsAndDurations() {
        assertEquals("0 Б", TrafficFormatter.formatBytes(-5))
        assertEquals("999 Б", TrafficFormatter.formatBytes(999))
        assertEquals("1.0 КБ", TrafficFormatter.formatBytes(1024))
        assertEquals("1.00 ГБ", TrafficFormatter.formatBytes(1024L * 1024L * 1024L))
        assertEquals("00:00", TrafficFormatter.formatDuration(0L))
        assertEquals("02:03:04", TrafficFormatter.formatDuration((2 * 3600 + 3 * 60 + 4) * 1000L))
    }

    @Test
    fun vpnLogger_capsRingBufferAt500LinesAndClears() {
        repeat(550) { idx ->
            VpnLogger.log("line-$idx")
        }
        val logs = VpnLogger.logsFlow.value
        assertEquals(500, logs.size)
        assertTrue(logs.first().contains("line-50"))
        assertTrue(logs.last().contains("line-549"))

        VpnLogger.clear()
        assertTrue(VpnLogger.logsFlow.value.isEmpty())
    }

    @Test
    fun vlessUrlParser_roundTripsXhttpExtraAndSpiderX() {
        val url = "vless://12345678-1234-1234-1234-123456789abc@vpn.example.com:443" +
            "?type=xhttp&security=reality&mode=stream-up&path=%2F58c3256e" +
            "&sni=addons.mozilla.org&fp=chrome&pbk=testPbk123&sid=58c3256e" +
            "&spx=%2Fcustom&extra=%7B%22noGRPCHeader%22%3Atrue%7D#XHTTP%20Node"
        val profile = VlessUrlParser.parse(url)
        assertNotNull(profile)
        assertEquals("xhttp", profile!!.type)
        assertEquals("stream-up", profile.xhttpMode)
        assertEquals("/custom", profile.spiderX)
        assertEquals("{\"noGRPCHeader\":true}", profile.extra)

        val reparsed = VlessUrlParser.parse(VlessUrlParser.toUrl(profile))
        assertNotNull(reparsed)
        assertEquals("/custom", reparsed!!.spiderX)
        assertEquals("{\"noGRPCHeader\":true}", reparsed.extra)
    }

    @Test
    fun mtuDetector_computesOptimalMtuAcrossTransportsAndOverrides() {
        val Mtu = com.example.network.MtuDetector

        // Wi-Fi standard 1500 link -> 1500 - 80 = 1420
        val wifi1500 = Mtu.computeEffectiveMtu(Mtu.AUTO_MTU, 1500, isCellular = false, isWifiOrEthernet = true, isVpnUnderlying = false)
        assertEquals(1420, wifi1500.mtu)
        assertTrue(wifi1500.isAuto)
        assertTrue(wifi1500.formatSummary().contains("1420"))

        // LTE/5G 1428 link -> 1428 - 80 = 1348
        val lte1428 = Mtu.computeEffectiveMtu(Mtu.AUTO_MTU, 1428, isCellular = true, isWifiOrEthernet = false, isVpnUnderlying = false)
        assertEquals(1348, lte1428.mtu)
        assertEquals("Мобильная", lte1428.transportLabel)

        // Low link MTU (1300) clamps to MIN_MTU 1280
        val lowLink = Mtu.computeEffectiveMtu(Mtu.AUTO_MTU, 1300, isCellular = true, isWifiOrEthernet = false, isVpnUnderlying = false)
        assertEquals(Mtu.MIN_MTU, lowLink.mtu)

        // Jumbo frame link (9000) clamps to MAX_MTU 1500
        val jumbo = Mtu.computeEffectiveMtu(Mtu.AUTO_MTU, 9000, isCellular = false, isWifiOrEthernet = true, isVpnUnderlying = false)
        assertEquals(Mtu.MAX_MTU, jumbo.mtu)

        // Unknown raw MTU fallbacks by transport
        assertEquals(Mtu.MIN_MTU, Mtu.computeEffectiveMtu(Mtu.AUTO_MTU, 0, isCellular = false, isWifiOrEthernet = false, isVpnUnderlying = true).mtu)
        assertEquals(Mtu.DEFAULT_CELLULAR_MTU, Mtu.computeEffectiveMtu(Mtu.AUTO_MTU, 0, isCellular = true, isWifiOrEthernet = false, isVpnUnderlying = false).mtu)
        assertEquals(Mtu.DEFAULT_WIFI_MTU, Mtu.computeEffectiveMtu(Mtu.AUTO_MTU, 0, isCellular = false, isWifiOrEthernet = true, isVpnUnderlying = false).mtu)
        assertEquals(Mtu.DEFAULT_FALLBACK_MTU, Mtu.computeEffectiveMtu(Mtu.AUTO_MTU, 0, isCellular = false, isWifiOrEthernet = false, isVpnUnderlying = false).mtu)

        // Manual override ignores link MTU and clamps to [1280..1500]
        val manualLow = Mtu.computeEffectiveMtu(900, 1500, isCellular = false, isWifiOrEthernet = true, isVpnUnderlying = false)
        assertEquals(Mtu.MIN_MTU, manualLow.mtu)
        assertFalse(manualLow.isAuto)
        assertTrue(manualLow.formatSummary().contains("вручную"))

        val manualHigh = Mtu.computeEffectiveMtu(2500, 1500, isCellular = false, isWifiOrEthernet = true, isVpnUnderlying = false)
        assertEquals(Mtu.MAX_MTU, manualHigh.mtu)

        assertEquals(Mtu.AUTO_MTU, Mtu.normalizeConfiguredMtu(Mtu.AUTO_MTU))
        assertEquals(Mtu.MIN_MTU, Mtu.normalizeConfiguredMtu(100))
        assertEquals(Mtu.MAX_MTU, Mtu.normalizeConfiguredMtu(9999))
    }

    @Test
    fun routingRule_normalizesWildcardsIpsCidrsAndSortsByPrecedence() {
        assertEquals("discord.com", RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "*.discord.com"))
        assertEquals("sub.example.com", RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, ".sub.example.com:8443/path"))
        assertEquals("185.60.216.0/22", RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "185.60.216.0/22"))
        assertEquals("2001:db8::/32", RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "2001:db8::/32"))
        assertEquals("1.1.1.1", RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "1.1.1.1"))
        assertEquals("", RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "*"))
        assertEquals("", RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "bad*domain.com"))
        assertEquals("", RoutingRule.normalize(RoutingRule.TYPE_DOMAIN, "bad domain.com"))

        assertTrue(RoutingRule.isIpOrCidr("185.60.216.0/22"))
        assertTrue(RoutingRule.isIpOrCidr("8.8.8.8"))
        assertTrue(RoutingRule.isIpOrCidr("2001:db8::/32"))
        assertFalse(RoutingRule.isIpOrCidr("example.com"))
        assertFalse(RoutingRule.isIpOrCidr("185.60.216.0/99"))
        assertFalse(RoutingRule.isIpOrCidr("999.1.1.1"))

        assertEquals("8.8.8.8/32", RoutingRule.toCidr("8.8.8.8"))
        assertEquals("185.60.216.0/22", RoutingRule.toCidr("185.60.216.0/22"))
        assertEquals("2001:db8::1/128", RoutingRule.toCidr("2001:db8::1"))

        val unsorted = listOf(
            RoutingRule(id = 1, type = RoutingRule.TYPE_GEOIP, value = "ru", action = RoutingRule.ACTION_DIRECT),
            RoutingRule(id = 2, type = RoutingRule.TYPE_GEOSITE, value = "youtube", action = RoutingRule.ACTION_PROXY),
            RoutingRule(id = 3, type = RoutingRule.TYPE_DOMAIN, value = "ads.youtube.com", action = RoutingRule.ACTION_BLOCK),
            RoutingRule(id = 4, type = RoutingRule.TYPE_DOMAIN, value = "studio.youtube.com", action = RoutingRule.ACTION_DIRECT),
            RoutingRule(id = 5, type = RoutingRule.TYPE_DOMAIN, value = "youtube.com", action = RoutingRule.ACTION_PROXY),
            RoutingRule(id = 6, type = RoutingRule.TYPE_GEOSITE, value = "category-ads-all", action = RoutingRule.ACTION_BLOCK)
        )
        val sorted = RoutingRule.sortByPrecedence(unsorted)
        assertEquals(listOf(3L, 4L, 5L, 6L, 2L, 1L), sorted.map { it.id })
    }

    @Test
    fun rulePresetEngine_resolvesInstalledPackagesOnlyAndSupportsGemini() {
        val installed = setOf(
            "com.discord",
            "com.google.android.apps.bard",
            "com.openai.chatgpt"
        )

        // All presets are strictly Per-App (TYPE_PROCESS + ACTION_PROXY) and resolve installed apps
        val discordRules = com.example.data.RulePresetEngine.resolveRules(
            com.example.data.RulePreset.DISCORD,
            installedPackageNames = installed
        )
        assertEquals(listOf("com.discord"), discordRules.map { it.value })
        assertTrue(discordRules.all { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY })

        // Gemini preset must include the Gemini app (com.google.android.apps.bard) when installed
        val geminiRules = com.example.data.RulePresetEngine.resolveRules(
            com.example.data.RulePreset.GEMINI_GOOGLE,
            installedPackageNames = installed
        )
        assertEquals(listOf("com.google.android.apps.bard"), geminiRules.map { it.value })
        assertTrue(geminiRules.all { it.type == RoutingRule.TYPE_PROCESS && it.action == RoutingRule.ACTION_PROXY })

        // AI_SERVICES resolves ChatGPT without stealing Gemini
        val aiRules = com.example.data.RulePresetEngine.resolveRules(
            com.example.data.RulePreset.AI_SERVICES,
            installedPackageNames = installed
        )
        assertEquals(listOf("com.openai.chatgpt"), aiRules.map { it.value })

        val storedGemini = geminiRules.map {
            RoutingRule(type = it.type, value = it.value, action = it.action)
        }
        assertTrue(com.example.data.RulePresetEngine.isActive(com.example.data.RulePreset.GEMINI_GOOGLE, storedGemini))
        assertFalse(com.example.data.RulePresetEngine.isActive(com.example.data.RulePreset.AI_SERVICES, storedGemini))
        assertTrue(com.example.data.RulePresetEngine.matchesPresetRule(com.example.data.RulePreset.GEMINI_GOOGLE, storedGemini.first()))

        // When no preset apps are installed on device, resolveRules returns an empty list (no phantom entries)
        val browsersNoApps = com.example.data.RulePresetEngine.resolveRules(
            com.example.data.RulePreset.BROWSERS,
            installedPackageNames = emptySet()
        )
        assertTrue(browsersNoApps.isEmpty())
    }

    @Test
    fun appDependencyResolver_expandsGeminiAndGoogleCompanionsWhenInstalled() {
        val installed = setOf(
            "com.google.android.apps.bard",
            "com.google.android.googlequicksearchbox",
            "com.google.android.gms",
            "com.google.android.webview"
            // Note: com.google.android.gsf intentionally omitted to verify installed check
        )
        val expanded = com.example.data.AppDependencyResolver.expandAllowedPackages(
            selectedPackages = listOf("com.google.android.apps.bard", "org.telegram.messenger", "com.google.android.apps.bard"),
            isInstalled = { it in installed || it == "org.telegram.messenger" }
        )
        assertEquals(listOf("com.google.android.apps.bard", "org.telegram.messenger"), expanded.primaryPackages)
        assertEquals(
            listOf(
                "com.google.android.googlequicksearchbox",
                "com.google.android.gms",
                "com.google.android.webview"
            ),
            expanded.companionPackages
        )
        assertFalse(expanded.allPackages.contains("com.google.android.gsf"))

        // When a companion is already explicitly selected, do not duplicate it in companionPackages
        val alreadySelected = com.example.data.AppDependencyResolver.expandAllowedPackages(
            selectedPackages = listOf("com.google.android.apps.bard", "com.google.android.googlequicksearchbox"),
            isInstalled = { it in installed }
        )
        assertFalse(alreadySelected.companionPackages.contains("com.google.android.googlequicksearchbox"))
        assertTrue(alreadySelected.companionPackages.contains("com.google.android.gms"))

        assertNotNull(com.example.data.AppDependencyResolver.companionSummaryLabel("com.google.android.apps.bard"))
        assertNotNull(com.example.data.AppDependencyResolver.companionSummaryLabel("com.google.android.googlequicksearchbox"))
        assertNull(com.example.data.AppDependencyResolver.companionSummaryLabel("org.telegram.messenger"))
    }

    @Test
    fun vlessVpnService_buildsHevTunnelConfigAndStripsAnsi() {
        val ymlIpv6 = com.example.vpn.VlessVpnService.buildHevTunnelConfig(
            socksPort = 20808,
            blockIpv6 = true,
            logFilePath = "/data/user/0/com.vlessok.app/files/hev_tunnel.log",
            mtu = 1360
        )
        assertTrue(ymlIpv6.contains("task-stack-size: 86016"))
        assertTrue(ymlIpv6.contains("log-level: 'error'"))
        assertTrue(ymlIpv6.contains("log-file: '/data/user/0/com.vlessok.app/files/hev_tunnel.log'"))
        assertTrue(ymlIpv6.contains("mtu: 1360"))
        assertTrue(ymlIpv6.contains("ipv4: '172.19.0.1'"))
        assertTrue(ymlIpv6.contains("ipv6: 'fd00:1::1'"))
        assertTrue(ymlIpv6.contains("port: 20808"))
        assertTrue(ymlIpv6.contains("udp: 'udp'"))

        val ymlClampedLow = com.example.vpn.VlessVpnService.buildHevTunnelConfig(
            socksPort = 20808,
            blockIpv6 = false,
            logFilePath = null,
            mtu = 500
        )
        assertTrue(ymlClampedLow.contains("mtu: 1280"))
        assertFalse(ymlClampedLow.contains("ipv6:"))
        assertFalse(ymlClampedLow.contains("log-file:"))

        assertEquals(
            "INFO inbound/mixed[mixed-in]: started",
            com.example.vpn.VlessVpnService.stripAnsiCodes("\u001B[36mINFO\u001B[0m inbound/mixed[mixed-in]: started")
        )
    }

    @Test
    fun vlessUrlParser_parsesAndRoundTripsHysteria2FullOptions() {
        val hy2Url = "hysteria2://superSecretAuth@hy2.example.com:443" +
            "?sni=cdn.example.com&insecure=1&obfs=salamander&obfs-password=obfsKey99" +
            "&mport=20000-50000&upmbps=100&downmbps=500&alpn=h3#HY2%20Fast"
        val profile = VlessUrlParser.parse(hy2Url)
        assertNotNull(profile)
        assertEquals(VlessProfile.PROTOCOL_HYSTERIA2, profile!!.protocol)
        assertTrue(profile.isHysteria2)
        assertFalse(profile.usesXrayCore)
        assertEquals("HY2", profile.protocolBadge)
        assertEquals("sing-box", profile.coreEngineLabel)
        assertEquals("superSecretAuth", profile.password)
        assertEquals("hy2.example.com", profile.server)
        assertEquals(443, profile.port)
        assertEquals("cdn.example.com", profile.sni)
        assertTrue(profile.allowInsecure)
        assertEquals("salamander", profile.obfsType)
        assertEquals("obfsKey99", profile.obfsPassword)
        assertEquals("20000-50000", profile.mport)
        assertEquals(100, profile.upMbps)
        assertEquals(500, profile.downMbps)
        assertEquals("h3", profile.alpn)
        assertEquals("HY2 Fast", profile.name)

        // Round-trip via toUrl
        val exported = VlessUrlParser.toUrl(profile)
        assertTrue(exported.startsWith("hysteria2://"))
        val reparsed = VlessUrlParser.parse(exported)
        assertNotNull(reparsed)
        assertEquals(profile.password, reparsed!!.password)
        assertEquals(profile.obfsType, reparsed.obfsType)
        assertEquals(profile.obfsPassword, reparsed.obfsPassword)
        assertEquals(profile.mport, reparsed.mport)
        assertEquals(profile.upMbps, reparsed.upMbps)
        assertEquals(profile.downMbps, reparsed.downMbps)
        assertEquals(profile.allowInsecure, reparsed.allowInsecure)
        assertEquals(profile.name, reparsed.name)

        // hy2:// alias + IPv6 + user:pass auth
        val hy2Short = "hy2://user:pass@[2001:db8::42]:8443?sni=ipv6.hy2.dev#IPv6%20HY2"
        val ipv6Hy2 = VlessUrlParser.parse(hy2Short)
        assertNotNull(ipv6Hy2)
        assertEquals("2001:db8::42", ipv6Hy2!!.server)
        assertEquals(8443, ipv6Hy2.port)
        assertEquals("user:pass", ipv6Hy2.password)

        // Error cases
        assertTrue(VlessUrlParser.parseWithResult("hy2://@example.com:443") is VlessUrlParser.ParseResult.Error)
        assertTrue(
            VlessUrlParser.parseWithResult("hysteria2://pass@example.com:443?obfs=salamander")
                is VlessUrlParser.ParseResult.Error
        )
        assertTrue(VlessUrlParser.isSupportedProfileUri(hy2Url))
        assertTrue(VlessUrlParser.isSupportedProfileUri(hy2Short))
        assertFalse(VlessUrlParser.isSupportedProfileUri("https://example.com/sub"))
    }

    @Test
    fun vlessUrlParser_parsesMixedVlessAndHysteria2Base64Subscription() {
        val raw = listOf(
            "vless://12345678-1234-1234-1234-123456789abc@vless.example.com:443?type=xhttp&security=reality&sni=dl.google.com&pbk=testPbk#VLESS-XHTTP",
            "hy2://secret123@hy2.example.com:443?sni=hy2.example.com&mport=30000-40000#HY2-Node"
        ).joinToString("\n")
        val b64 = java.util.Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))

        val result = VlessUrlParser.parseMultiple(b64)
        assertEquals(0, result.errorCount)
        val parsed = result.profiles
        assertEquals(2, parsed.size)
        assertEquals(VlessProfile.PROTOCOL_VLESS, parsed[0].protocol)
        assertTrue(parsed[0].usesXrayCore)
        assertEquals(VlessProfile.PROTOCOL_HYSTERIA2, parsed[1].protocol)
        assertFalse(parsed[1].usesXrayCore)
        assertEquals("30000-40000", parsed[1].mport)
    }

    @Test
    fun subscriptionFetcher_parsesUserInfoAndBase64ProfileTitleHeaders() {
        val meta = com.example.network.SubscriptionFetcher.parseUserInfoHeader(
            "upload=1048576; download=2097152; total=10737418240; expire=1893456000"
        )
        assertEquals(1048576L, meta.uploadBytes)
        assertEquals(2097152L, meta.downloadBytes)
        assertEquals(10737418240L, meta.totalBytes)
        assertEquals(1893456000L, meta.expireEpochSec)

        val encodedTitle = "base64:" + java.util.Base64.getEncoder().encodeToString("Европа VIP".toByteArray(Charsets.UTF_8))
        assertEquals("Европа VIP", com.example.network.SubscriptionFetcher.parseProfileTitleHeader(encodedTitle))
        assertEquals("Plain Sub", com.example.network.SubscriptionFetcher.parseProfileTitleHeader("Plain%20Sub"))
        assertEquals("sub.example.com", com.example.network.SubscriptionFetcher.defaultSubscriptionName("https://sub.example.com/api/v1/client"))
    }

    @Test
    fun singBoxConfigGenerator_formatsHysteria2ServerPorts() {
        assertEquals(
            listOf("20000:50000"),
            com.example.config.SingBoxConfigGenerator.formatSingBoxServerPorts("20000-50000")
        )
        assertEquals(
            listOf("20000:30000", "40000:40000"),
            com.example.config.SingBoxConfigGenerator.formatSingBoxServerPorts("20000-30000,40000")
        )
        assertTrue(com.example.config.SingBoxConfigGenerator.formatSingBoxServerPorts("bad-port").isEmpty())
    }

    @Test
    fun appTelemetry_validatesKeysFiltersNoiseAndRedactsSecretsAndIps() {
        val Telemetry = com.example.telemetry.AppTelemetry

        assertFalse(Telemetry.isValidApiKey(""))
        assertFalse(Telemetry.isValidApiKey("short"))
        assertFalse(Telemetry.isValidApiKey("PLACEHOLDER"))
        assertFalse(Telemetry.isValidApiKey("YOUR_APPMETRICA_API_KEY_HERE"))
        assertFalse(Telemetry.isValidApiKey("APPMETRICA_API_KEY_DEFAULT_VALUE"))
        assertTrue(Telemetry.isValidApiKey("12345678-abcd-ef01-2345-6789abcdef01"))

        // Noise filtering: drop repetitive core connection traffic, keep errors/warnings/startup/actions
        assertFalse(Telemetry.shouldForwardLogLine("12:00:01 [Core] INFO inbound/mixed[mixed-in]: accepted tcp:1.2.3.4:443"))
        assertFalse(Telemetry.shouldForwardLogLine("12:00:01 [Core] [Info] proxy/socks: accepted udp:8.8.4.4:53"))
        assertTrue(Telemetry.shouldForwardLogLine("12:00:01 [Core] ERROR transport/internet/reality: REALITY: invalid handshake"))
        assertTrue(Telemetry.shouldForwardLogLine("12:00:01 [Core] sing-box started (0.04s)"))
        assertTrue(Telemetry.shouldForwardLogLine("12:00:01 [VPN] Подключено успешно"))
        assertTrue(Telemetry.shouldForwardLogLine("12:00:01 [Действие] Переключение режима -> RULE"))
        assertFalse(Telemetry.shouldForwardLogLine("   "))

        // Secret + IP sanitization preserves safe loopback/TUN/public DNS while redacting private/server IPs & keys
        val sensitive = "IP сервера vpn.secret.org -> 185.22.11.10 | Внешний IP: 203.0.113.77 | Локальный DNS: 192.168.1.1 | " +
            "SOCKS 127.0.0.1 TUN 172.19.0.1 DoH 1.1.1.1 | " +
            "vless://a5b4c3d2-1111-2222-3333-44445555ab89@185.22.11.10:443?pbk=tjB9secretPublicKeyValue5qE0&sid=deadbeef"
        val sanitized = Telemetry.sanitizeTelemetryText(sensitive)
        assertFalse("Server host must be stripped", sanitized.contains("vpn.secret.org"))
        assertFalse("Server IP must be stripped", sanitized.contains("185.22.11.10"))
        assertFalse("Exit IP must be stripped", sanitized.contains("203.0.113.77"))
        assertFalse("Local DNS IP must be stripped", sanitized.contains("192.168.1.1"))
        assertFalse("UUID must be masked", sanitized.contains("a5b4c3d2-1111-2222-3333-44445555ab89"))
        assertFalse("PBK must be masked", sanitized.contains("tjB9secretPublicKeyValue5qE0"))
        assertTrue("Loopback IP should remain readable", sanitized.contains("127.0.0.1"))
        assertTrue("TUN IP should remain readable", sanitized.contains("172.19.0.1"))
        assertTrue("Public DoH IP should remain readable", sanitized.contains("1.1.1.1"))
    }

    @Test
    fun appUpdateChecker_validatesRepoSlugAndComparesSemVer() {
        val Updater = com.example.network.AppUpdateChecker

        // Repo slug validation
        assertFalse(Updater.isValidRepoSlug(""))
        assertFalse(Updater.isValidRepoSlug(null))
        assertFalse(Updater.isValidRepoSlug("GITHUB_REPO_DEFAULT_VALUE"))
        assertFalse(Updater.isValidRepoSlug("YOUR_OWNER/YOUR_REPO"))
        assertFalse(Updater.isValidRepoSlug("owner/placeholder"))
        assertFalse(Updater.isValidRepoSlug("just-one-part"))
        assertFalse(Updater.isValidRepoSlug("owner/repo/extra"))
        assertFalse(Updater.isValidRepoSlug("https://github.com/owner/repo"))
        assertTrue(Updater.isValidRepoSlug("my-org/vlessok"))
        assertTrue(Updater.isValidRepoSlug("user_1/vlessok.android"))

        // SemVer comparison
        assertEquals(0, Updater.compareSemVer("1.3.1", "v1.3.1"))
        assertEquals(0, Updater.compareSemVer("V1.3.1+build6", "1.3.1"))
        assertTrue(Updater.compareSemVer("1.3.2", "1.3.1") > 0)
        assertTrue(Updater.compareSemVer("v1.10.0", "v1.2.9") > 0)
        assertTrue(Updater.compareSemVer("2.0.0", "1.99.99") > 0)
        assertTrue(Updater.compareSemVer("1.3.1", "1.3.1-rc1") > 0)
        assertTrue(Updater.compareSemVer("1.3.1-beta2", "1.3.1-beta1") > 0)
        assertTrue(Updater.compareSemVer("1.3.0", "1.3.1") < 0)

        assertTrue(Updater.isNewerVersion("v1.3.2", "1.3.1"))
        assertTrue(Updater.isNewerVersion("v1.4.0", "1.3.1"))
        assertFalse(Updater.isNewerVersion("v1.3.1", "1.3.1"))
        assertFalse(Updater.isNewerVersion("v1.3.0", "1.3.1"))
        assertFalse(Updater.isNewerVersion("v1.3.1-rc1", "1.3.1"))
    }
}
