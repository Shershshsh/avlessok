package com.example.data

/**
 * Resolves hidden/system Android companion packages required for certain apps
 * (most notably Google Gemini, which delegates auth, Play Integrity, and Assistant
 * networking to the Google app, Google Play Services, and WebView) to function
 * properly when Android Per-App VPN allowlisting is active.
 */
object AppDependencyResolver {

    data class ResolutionResult(
        val primaryPackages: List<String>,
        val companionPackages: List<String>
    ) {
        val allPackages: List<String>
            get() = (primaryPackages + companionPackages).distinct()
    }

    private val companionMap: Map<String, List<String>> = mapOf(
        "com.google.android.apps.bard" to listOf(
            "com.google.android.googlequicksearchbox",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.webview"
        ),
        "com.google.android.googlequicksearchbox" to listOf(
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.webview"
        )
    )

    fun companionSummaryLabel(packageName: String): String? {
        return when (packageName) {
            "com.google.android.apps.bard" -> "+ Google и Play Сервисы"
            "com.google.android.googlequicksearchbox" -> "+ Play Сервисы"
            else -> null
        }
    }

    fun companionPackagesFor(packageName: String): List<String> {
        return companionMap[packageName].orEmpty()
    }

    fun expandAllowedPackages(
        selectedPackages: Collection<String>,
        isInstalled: (String) -> Boolean
    ): ResolutionResult {
        val primary = selectedPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val primarySet = primary.toSet()

        val companions = linkedSetOf<String>()
        for (pkg in primary) {
            for (dep in companionPackagesFor(pkg)) {
                if (dep !in primarySet && isInstalled(dep)) {
                    companions.add(dep)
                }
            }
        }
        return ResolutionResult(
            primaryPackages = primary,
            companionPackages = companions.toList()
        )
    }
}
