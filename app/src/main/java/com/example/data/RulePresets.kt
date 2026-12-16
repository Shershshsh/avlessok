package com.example.data

enum class RulePreset(
    val title: String,
    val candidatePackages: List<String> = emptyList(),
    val legacyPackages: List<String> = emptyList(),
    val domains: List<String> = emptyList(),
    val geosites: List<String> = emptyList(),
    val action: String = RoutingRule.ACTION_PROXY
) {
    GEMINI_GOOGLE(
        title = "Gemini / Google AI",
        legacyPackages = listOf(
            "com.google.android.apps.bard"
        ),
        domains = listOf(
            // Web & Developer AI surfaces
            "gemini.google.com",
            "bard.google.com",
            "aistudio.google.com",
            "makersuite.google.com",
            "ai.google.dev",
            "notebooklm.google.com",
            "labs.google",
            "jules.google.com",
            "deepmind.com",
            "deepmind.google",
            // Gemini Android app & Google AI backend APIs
            "robinfrontend-pa.googleapis.com",
            "generativelanguage.googleapis.com",
            "alkalimakersuite-pa.clients6.google.com",
            "assistant-s3-pa.googleapis.com",
            "proactivebackend-pa.googleapis.com",
            "waa-pa.clients6.google.com",
            "growth-pa.googleapis.com",
            "geller-pa.googleapis.com",
            "footprints-pa.googleapis.com",
            "people-pa.googleapis.com",
            "ogads-pa.clients6.google.com",
            "signaler-pa.clients6.google.com",
            "clients6.google.com",
            "clients4.google.com",
            "apis.google.com",
            // Google account / Play eligibility / CDN used by Gemini app & web
            "play.googleapis.com",
            "accounts.google.com",
            "oauth2.googleapis.com",
            "googleusercontent.com",
            "gstatic.com"
        )
    ),
    AI_SERVICES(
        title = "ChatGPT / AI",
        legacyPackages = listOf(
            "com.openai.chatgpt",
            "com.anthropic.claude",
            "com.google.android.apps.bard"
        ),
        domains = listOf(
            "openai.com",
            "chatgpt.com",
            "oaistatic.com",
            "oaiusercontent.com",
            "auth0.openai.com",
            "claude.ai",
            "claude.com",
            "anthropic.com",
            "perplexity.ai",
            "pplx.ai",
            "x.ai",
            "grok.com",
            "copilot.microsoft.com"
        )
    ),
    TELEGRAM(
        title = "Telegram",
        legacyPackages = listOf(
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
    YOUTUBE(
        title = "YouTube",
        legacyPackages = listOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "com.vanced.android.youtube",
            "com.google.android.apps.youtube.music"
        ),
        domains = listOf("youtube.com", "youtu.be", "googlevideo.com", "ytimg.com")
    ),
    DISCORD(
        title = "Discord",
        legacyPackages = listOf("com.discord"),
        domains = listOf("discord.com", "discord.gg", "discordapp.com", "discord.media")
    ),
    INSTAGRAM(
        title = "Instagram",
        legacyPackages = listOf("com.instagram.android", "com.instagram.lite"),
        domains = listOf("instagram.com", "cdninstagram.com")
    ),
    TIKTOK_X(
        title = "TikTok и X",
        legacyPackages = listOf(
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

        // Service presets with domains/geosites route strictly by domain/IP so they never hijack
        // Android into strict Per-App allowlist mode and exclude Chrome or companion Google apps.
        if (preset.candidatePackages.isNotEmpty()) {
            val matchedInstalled = preset.candidatePackages.filter { it in installedPackageNames }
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
            RoutingRule.TYPE_PROCESS -> preset.candidatePackages.any { it.equals(rule.value, ignoreCase = true) } ||
                preset.legacyPackages.any { it.equals(rule.value, ignoreCase = true) }
            RoutingRule.TYPE_DOMAIN -> preset.domains.any { it.equals(rule.value, ignoreCase = true) }
            RoutingRule.TYPE_GEOSITE -> preset.geosites.any { it.equals(rule.value, ignoreCase = true) }
            else -> false
        }
    }
}
