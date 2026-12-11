package com.example.data

enum class RulePreset(
    val title: String,
    val candidatePackages: List<String> = emptyList(),
    val domains: List<String> = emptyList(),
    val geosites: List<String> = emptyList(),
    val action: String = RoutingRule.ACTION_PROXY
) {
    YOUTUBE(
        title = "YouTube",
        candidatePackages = listOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "com.vanced.android.youtube",
            "com.google.android.apps.youtube.music"
        ),
        domains = listOf("youtube.com", "youtu.be", "googlevideo.com", "ytimg.com")
    ),
    DISCORD(
        title = "Discord",
        candidatePackages = listOf("com.discord"),
        domains = listOf("discord.com", "discord.gg", "discordapp.com", "discord.media")
    ),
    INSTAGRAM(
        title = "Instagram",
        candidatePackages = listOf("com.instagram.android", "com.instagram.lite"),
        domains = listOf("instagram.com", "cdninstagram.com")
    ),
    TELEGRAM(
        title = "Telegram",
        candidatePackages = listOf(
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.telegram.messenger.beta",
            "org.thunderdog.challegram",
            "tw.nekomimi.nekogram",
            "uz.unnarsx.cherrygram",
            "com.exteragram.messenger",
            "com.radolyn.ayugram",
            "org.telegram.plus",
            "xyz.nextalone.nagram",
            "nekox.messenger",
            "org.vidogram.messenger"
        ),
        domains = listOf(
            "t.me",
            "telegram.org",
            "tdesktop.com",
            "telesco.pe",
            "tg.dev",
            "telegra.ph",
            "cdn-telegram.org",
            // Official Telegram DC IPv4 CIDRs (MTProto connects directly by IP without DNS/SNI)
            "91.108.4.0/22",
            "91.108.8.0/22",
            "91.108.12.0/22",
            "91.108.16.0/22",
            "91.108.20.0/22",
            "91.108.56.0/22",
            "91.105.192.0/23",
            "149.154.160.0/20",
            "185.76.151.0/24",
            "95.161.64.0/20"
        )
    ),
    AI_SERVICES(
        title = "ChatGPT / AI",
        candidatePackages = listOf(
            "com.openai.chatgpt",
            "com.anthropic.claude",
            "com.google.android.apps.bard"
        ),
        domains = listOf("openai.com", "chatgpt.com", "claude.ai", "anthropic.com", "gemini.google.com")
    ),
    TIKTOK_X(
        title = "TikTok и X",
        candidatePackages = listOf(
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.twitter.android"
        ),
        domains = listOf("tiktok.com", "x.com", "twitter.com", "twimg.com")
    ),
    BROWSERS(
        title = "Браузеры",
        candidatePackages = listOf(
            "com.android.chrome",
            "org.mozilla.firefox",
            "com.brave.browser",
            "com.opera.browser",
            "com.yandex.browser",
            "com.microsoft.emmx"
        )
    ),
    BLOCK_ADS(
        title = "Блок рекламы",
        geosites = listOf("category-ads-all"),
        action = RoutingRule.ACTION_BLOCK
    )
}

object RulePresetEngine {

    data class RuleSpec(
        val type: String,
        val value: String,
        val action: String
    )

    fun resolveRules(preset: RulePreset, installedPackageNames: Set<String>): List<RuleSpec> {
        val result = mutableListOf<RuleSpec>()

        if (preset.candidatePackages.isNotEmpty()) {
            val matchedInstalled = preset.candidatePackages.filter { it in installedPackageNames }
            // Only add uninstalled fallback package when preset has NO domain/geosite rules (e.g. BROWSERS)
            val packagesToAdd = when {
                matchedInstalled.isNotEmpty() -> matchedInstalled
                preset.domains.isEmpty() && preset.geosites.isEmpty() -> listOf(preset.candidatePackages.first())
                else -> emptyList()
            }
            for (pkg in packagesToAdd) {
                result.add(RuleSpec(RoutingRule.TYPE_PROCESS, pkg, preset.action))
            }
        }

        for (domain in preset.domains) {
            result.add(RuleSpec(RoutingRule.TYPE_DOMAIN, domain, preset.action))
        }

        for (geosite in preset.geosites) {
            result.add(RuleSpec(RoutingRule.TYPE_GEOSITE, geosite, preset.action))
        }

        return result
    }

    fun isActive(preset: RulePreset, currentRules: List<RoutingRule>): Boolean {
        val domainsMatched = preset.domains.all { domain ->
            currentRules.any {
                it.type == RoutingRule.TYPE_DOMAIN &&
                    it.value.equals(domain, ignoreCase = true) &&
                    it.action == preset.action
            }
        }
        val geositesMatched = preset.geosites.all { gs ->
            currentRules.any {
                it.type == RoutingRule.TYPE_GEOSITE &&
                    it.value.equals(gs, ignoreCase = true) &&
                    it.action == preset.action
            }
        }
        val hasDomainOrGeo = preset.domains.isNotEmpty() || preset.geosites.isNotEmpty()
        val packageMatched = if (preset.candidatePackages.isEmpty() || hasDomainOrGeo) {
            true
        } else {
            preset.candidatePackages.any { pkg ->
                currentRules.any {
                    it.type == RoutingRule.TYPE_PROCESS &&
                        it.value.equals(pkg, ignoreCase = true) &&
                        it.action == preset.action
                }
            }
        }
        return domainsMatched && geositesMatched && packageMatched
    }

    fun matchesPresetRule(preset: RulePreset, rule: RoutingRule): Boolean {
        if (rule.action != preset.action) return false
        return when (rule.type) {
            RoutingRule.TYPE_PROCESS -> preset.candidatePackages.any { it.equals(rule.value, ignoreCase = true) }
            RoutingRule.TYPE_DOMAIN -> preset.domains.any { it.equals(rule.value, ignoreCase = true) }
            RoutingRule.TYPE_GEOSITE -> preset.geosites.any { it.equals(rule.value, ignoreCase = true) }
            else -> false
        }
    }
}
