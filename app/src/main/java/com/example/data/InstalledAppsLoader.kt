package com.example.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

/**
 * Loads launchable applications and resolves installed packages for per-app routing and presets.
 */
object InstalledAppsLoader {

    fun load(context: Context, existingProcessRules: List<RoutingRule>): List<InstalledApp> {
        val pm = context.packageManager
        val myPackage = context.packageName

        val launcherIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveList = pm.queryIntentActivities(launcherIntent, 0)
        val appMap = mutableMapOf<String, InstalledApp>()

        for (info in resolveList) {
            val pkg = info.activityInfo.packageName
            if (pkg == myPackage) continue
            if (!appMap.containsKey(pkg)) {
                val name = info.loadLabel(pm).toString()
                val icon = try { info.loadIcon(pm) } catch (_: Exception) { null }
                val isSystem = (info.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                appMap[pkg] = InstalledApp(
                    packageName = pkg,
                    name = name,
                    icon = icon,
                    isSystemApp = isSystem
                )
            }
        }

        for (rule in existingProcessRules) {
            if (rule.type != RoutingRule.TYPE_PROCESS || appMap.containsKey(rule.value)) continue
            appMap[rule.value] = loadSingleApp(pm, rule.value)
        }

        return appMap.values.sortedBy { it.name.lowercase() }
    }

    fun resolveInstalledPackageSet(
        context: Context,
        cachedApps: List<InstalledApp>,
        candidatePackages: Collection<String>
    ): Set<String> {
        val pm = context.packageManager
        return buildSet {
            addAll(cachedApps.map { it.packageName })
            for (pkg in candidatePackages) {
                val exists = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getApplicationInfo(pkg, 0)
                    }
                    true
                } catch (_: Exception) {
                    false
                }
                if (exists) add(pkg)
            }
        }
    }

    private fun loadSingleApp(pm: PackageManager, packageName: String): InstalledApp {
        return try {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            val name = pm.getApplicationLabel(appInfo).toString()
            val icon = try { pm.getApplicationIcon(appInfo) } catch (_: Exception) { null }
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            InstalledApp(
                packageName = packageName,
                name = name,
                icon = icon,
                isSystemApp = isSystem
            )
        } catch (_: Exception) {
            InstalledApp(
                packageName = packageName,
                name = packageName,
                icon = null,
                isSystemApp = false
            )
        }
    }
}
