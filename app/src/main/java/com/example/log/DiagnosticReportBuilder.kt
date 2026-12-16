package com.example.log

import android.content.Context
import android.content.Intent
import com.example.data.RoutingRule
import com.example.data.VlessProfile
import com.example.data.VpnSettings
import com.example.network.LatencyChecker
import com.example.vpn.TunnelHealthWarning
import com.example.vpn.VlessVpnService

/**
 * Assembles secret-redacted diagnostic reports for clipboard export and FileProvider sharing.
 */
object DiagnosticReportBuilder {

    data class Snapshot(
        val status: VlessVpnService.ConnectionStatus,
        val activeProfile: VlessProfile?,
        val selectedProfile: VlessProfile?,
        val settings: VpnSettings,
        val coreVersion: String,
        val corePid: Int,
        val tunFd: Int,
        val activeMtu: Int,
        val activeMtuSummary: String,
        val latencyMs: Long?,
        val exitIpInfo: LatencyChecker.ExitIpInfo?,
        val healthWarning: TunnelHealthWarning?,
        val routingRules: List<RoutingRule>,
        val coreOutputLines: List<String>,
        val lastCoreOutput: String,
        val lastConfig: String
    )

    fun buildExtraSections(snapshot: Snapshot): List<Pair<String, String>> {
        val sections = mutableListOf<Pair<String, String>>()
        val targetProfile = snapshot.activeProfile ?: snapshot.selectedProfile

        val statusSummary = buildString {
            appendLine("Status: ${snapshot.status.name}")
            appendLine("RoutingMode: ${snapshot.settings.routingMode}")
            appendLine("DnsLeakProtection: ${snapshot.settings.dnsLeakProtection}")
            appendLine("BlockIpv6: ${snapshot.settings.blockIpv6}")
            appendLine("AutoConnectOnBoot: ${snapshot.settings.autoConnectOnBoot}")
            if (targetProfile != null) {
                appendLine(
                    "Profile: ${targetProfile.name} (${targetProfile.protocolBadge}, " +
                        "${targetProfile.server}:${targetProfile.port}, transport=${targetProfile.type}, " +
                        "security=${targetProfile.security})"
                )
            } else {
                appendLine("Profile: none")
            }
            appendLine("CoreVersion: ${snapshot.coreVersion.ifBlank { "unknown" }}")
            appendLine("CorePID: ${snapshot.corePid}, TunFD: ${snapshot.tunFd}")
            appendLine("MTU: ${snapshot.activeMtu} (${snapshot.activeMtuSummary.ifBlank { "Авто" }})")
            appendLine("Latency: ${snapshot.latencyMs?.let { "$it ms" } ?: "n/a"}")
            appendLine(
                "ExitIP: ${
                    snapshot.exitIpInfo?.let {
                        val cc = if (it.countryCode.isNotEmpty()) " (${it.countryCode})" else ""
                        "${it.ip}$cc"
                    } ?: "n/a"
                }"
            )
            snapshot.healthWarning?.let { w ->
                appendLine("HealthWarning: [${w.code}] ${w.title} — ${w.message}")
            }
        }.trimEnd()
        sections.add("Состояние VPN и параметры" to statusSummary)

        val appRulesCount = snapshot.routingRules.count { it.type == RoutingRule.TYPE_PROCESS }
        val domainRulesCount = snapshot.routingRules.count { it.type == RoutingRule.TYPE_DOMAIN }
        val geoIpRulesCount = snapshot.routingRules.count { it.type == RoutingRule.TYPE_GEOIP }
        val geoSiteRulesCount = snapshot.routingRules.count { it.type == RoutingRule.TYPE_GEOSITE }
        val rulesSummary = buildString {
            appendLine("Всего правил: ${snapshot.routingRules.size}")
            appendLine("Приложения: $appRulesCount | Домены: $domainRulesCount | GeoIP: $geoIpRulesCount | Geosite: $geoSiteRulesCount")
            snapshot.routingRules.take(40).forEach { r ->
                appendLine(" - ${r.type}: ${r.value} -> ${r.action}")
            }
            if (snapshot.routingRules.size > 40) {
                appendLine(" ... и ещё ${snapshot.routingRules.size - 40}")
            }
        }.trimEnd()
        sections.add("Правила маршрутизации" to rulesSummary)

        val coreLogText = if (snapshot.coreOutputLines.isNotEmpty()) {
            snapshot.coreOutputLines.joinToString("\n")
        } else {
            snapshot.lastCoreOutput
        }
        if (coreLogText.isNotBlank()) {
            sections.add("Вывод ядра (последние строки)" to VpnLogger.redactSecrets(coreLogText))
        }

        if (snapshot.lastConfig.isNotBlank()) {
            sections.add("Конфигурация ядра (ключи скрыты)" to VpnLogger.redactSecrets(snapshot.lastConfig))
        }

        return sections
    }

    fun buildClipboardText(snapshot: Snapshot, recentAppLogs: List<String>): String {
        val sections = buildExtraSections(snapshot)
        return buildString {
            appendLine("=== vlessok Diagnostic Report (secrets redacted) ===")
            sections.forEach { (title, body) ->
                appendLine()
                appendLine("[$title]")
                appendLine(VpnLogger.redactSecrets(body))
            }
            appendLine()
            appendLine("[Журнал приложения]")
            recentAppLogs.takeLast(120).forEach { line ->
                appendLine(VpnLogger.redactSecrets(line))
            }
        }.trimEnd()
    }

    fun createShareIntent(context: Context, snapshot: Snapshot): Intent? {
        VpnLogger.logAction("Диагностика", "Сформирован файл отчёта для отправки")
        return runCatching {
            VpnLogger.createShareLogIntent(context, buildExtraSections(snapshot))
        }.getOrNull()
    }
}
