package com.example.data

/**
 * Curated one-tap Per-App VPN presets.
 *
 * Each preset targets real installed Android application packages (TYPE_PROCESS + ACTION_PROXY)
 * enforced via Android VpnService.Builder.addAllowedApplication(). Companion system dependencies
 * (such as Google App, Play Services, GSF, and WebView for Gemini) are automatically attached at
 * tunnel startup by [AppDependencyResolver].
 */
enum class RulePreset(
    val title: String,
    val candidatePackages: List<String>,
    val action: String = RoutingRule.ACTION_PROXY
) {
    GEMINI_GOOGLE(
        title = "Gemini",
        candidatePackages = listOf(
            "com.google.android.apps.bard"
        )
    ),
    AI_SERVICES(
        title = "ChatGPT / AI",
        candidatePackages = listOf(
            "com.openai.chatgpt",
            "com.anthropic.claude",
            "ai.perplexity.app.android",
            "com.deepseek.chat"
        )
    ),
    YOUTUBE(
        title = "YouTube",
        candidatePackages = listOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "com.vanced.android.youtube",
            "com.google.android.apps.youtube.music"
        )
    ),
    INSTAGRAM(
        title = "Instagram",
        candidatePackages = listOf(
            "com.instagram.android",
            "com.instagram.lite"
        )
    ),
    DISCORD(
        title = "Discord",
        candidatePackages = listOf(
            "com.discord"
        )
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
        )
    ),
    TIKTOK_X(
        title = "TikTok и X",
        candidatePackages = listOf(
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.twitter.android"
        )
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
    )
}

object RulePresetEngine {

    data class RuleSpec(
        val type: String,
        val value: String,
        val action: String
    )

    /**
     * Resolves only the candidate packages from [preset] that are actually installed on the device.
     */
    fun resolveRules(preset: RulePreset, installedPackageNames: Set<String>): List<RuleSpec> {
        val installedLower = installedPackageNames.map { it.lowercase() }.toSet()
        return preset.candidatePackages
            .filter { it.lowercase() in installedLower }
            .map { pkg -> RuleSpec(RoutingRule.TYPE_PROCESS, pkg, preset.action) }
    }

    fun isActive(preset: RulePreset, currentRules: List<RoutingRule>): Boolean {
        return preset.candidatePackages.any { pkg ->
            currentRules.any {
                it.type == RoutingRule.TYPE_PROCESS &&
                    it.value.equals(pkg, ignoreCase = true) &&
                    it.action == preset.action
            }
        }
    }

    fun matchesPresetRule(preset: RulePreset, rule: RoutingRule): Boolean {
        if (rule.type != RoutingRule.TYPE_PROCESS || rule.action != preset.action) return false
        return preset.candidatePackages.any { it.equals(rule.value, ignoreCase = true) }
    }
}
