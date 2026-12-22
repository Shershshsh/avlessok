package com.example.config

import com.example.data.RoutingRule
import com.example.data.VlessProfile
import org.json.JSONArray
import org.json.JSONObject

object SingBoxConfigGenerator {

    /**
     * Generates a compliant sing-box 1.13+ JSON configuration based on the selected profile,
     * routing mode ("GLOBAL" or "RULE" Per-App), and DNS/IPv6 leak protections.
     *
     * Per-app allowlisting (TYPE_PROCESS + ACTION_PROXY) is enforced at the Android OS level inside
     * VlessVpnService.establishTun() via VpnService.Builder.addAllowedApplication(). Inside TUN,
     * all allowed app traffic is routed through `proxy` with encrypted remote DoH DNS.
     */
    fun generate(
        profile: VlessProfile,
        routingMode: String,
        rules: List<RoutingRule>,
        dnsLeakProtection: Boolean = true,
        blockIpv6: Boolean = true,
        serverIp: String = "",
        effectivePerAppProxy: Boolean? = null,
        localDnsIp: String = ""
    ): String {
        val root = JSONObject()

        // 1. Log Config
        val log = JSONObject().apply {
            put("level", "info")
            put("timestamp", true)
        }
        root.put("log", log)

        val isGlobal = routingMode.equals("GLOBAL", ignoreCase = true)
        val proxyAppRules = rules.filter { it.action == RoutingRule.ACTION_PROXY && it.type == RoutingRule.TYPE_PROCESS }
        val isPerAppProxy = effectivePerAppProxy ?: (!isGlobal && proxyAppRules.isNotEmpty())
        val routeThroughProxy = isGlobal || isPerAppProxy

        // 2. DNS Config
        val dns = JSONObject()
        val dnsServers = JSONArray()

        val serverIsDomain = profile.server.isNotBlank() &&
            !profile.server.matches(Regex("^(\\d{1,3}\\.){3}\\d{1,3}$")) &&
            !profile.server.contains(":")
        val hasPredefinedServerHost = serverIsDomain && serverIp.isNotBlank()

        if (hasPredefinedServerHost) {
            dnsServers.put(JSONObject().apply {
                put("type", "hosts")
                put("tag", "hosts-dns")
                put("predefined", JSONObject().put(profile.server, JSONArray().put(serverIp)))
            })
        }

        // Remote secure encrypted DNS routed through proxy (IP server avoids local-dns bootstrap)
        val remoteDns = JSONObject().apply {
            put("type", "https")
            put("tag", "remote-dns")
            put("server", "1.1.1.1")
            put("detour", "proxy")
        }
        dnsServers.put(remoteDns)

        // Direct local DNS: prefer device's working underlying network DNS
        val effectiveLocalDns = localDnsIp.trim().ifEmpty { "8.8.8.8" }
        val directDns = JSONObject().apply {
            put("type", "udp")
            put("tag", "local-dns")
            put("server", effectiveLocalDns)
        }
        dnsServers.put(directDns)

        dns.put("servers", dnsServers)

        val defaultDnsTag = if (dnsLeakProtection && routeThroughProxy) "remote-dns" else "local-dns"
        dns.put("final", defaultDnsTag)

        if (hasPredefinedServerHost) {
            val dnsRules = JSONArray().put(
                JSONObject().apply {
                    put("domain", JSONArray().put(profile.server))
                    put("server", "hosts-dns")
                }
            )
            dns.put("rules", dnsRules)
        }

        dns.put("strategy", if (blockIpv6) "ipv4_only" else "prefer_ipv4")
        root.put("dns", dns)

        // 3. Inbounds (Mixed HTTP / SOCKS5 proxy on localhost for tun2socks)
        val inbounds = JSONArray()
        val mixedInbound = JSONObject().apply {
            put("type", "mixed")
            put("tag", "mixed-in")
            put("listen", "127.0.0.1")
            put("listen_port", 20808)
        }
        inbounds.put(mixedInbound)

        // Dedicated probe inbound for in-app tunnel latency & exit-IP checks regardless of mode
        val probeInbound = JSONObject().apply {
            put("type", "socks")
            put("tag", "probe-in")
            put("listen", "127.0.0.1")
            put("listen_port", 20809)
        }
        inbounds.put(probeInbound)
        root.put("inbounds", inbounds)

        // 4. Outbounds
        val outbounds = JSONArray()
        val proxy = if (profile.isHysteria2) {
            buildHysteria2Outbound(profile)
        } else {
            buildVlessOutbound(profile)
        }
        if (hasPredefinedServerHost) {
            proxy.put("domain_resolver", "hosts-dns")
        }

        outbounds.put(proxy)
        outbounds.put(JSONObject().apply {
            put("type", "direct")
            put("tag", "direct")
        })
        outbounds.put(JSONObject().apply {
            put("type", "block")
            put("tag", "block")
        })
        root.put("outbounds", outbounds)

        // 5. Routing Config (pure GLOBAL / Per-App)
        val route = JSONObject()
        val routeRules = JSONArray()

        // Route in-app diagnostic probes FIRST
        routeRules.put(JSONObject().apply {
            put("inbound", JSONArray().put("probe-in"))
            put("outbound", "proxy")
        })

        // Sniff protocol & domain first for TUN traffic
        routeRules.put(JSONObject().put("action", "sniff"))

        // Hijack DNS packets to sing-box DNS module
        routeRules.put(JSONObject().apply {
            put("protocol", "dns")
            put("action", "hijack-dns")
        })

        // Explicitly reject IPv6 traffic immediately when IPv6 leak guard is active
        if (blockIpv6) {
            routeRules.put(JSONObject().apply {
                put("ip_version", 6)
                put("action", "reject")
            })
        }

        // Prevent server routing loops at core level
        val isServerIp = serverIp.isNotEmpty()
        if (isServerIp) {
            routeRules.put(JSONObject().apply {
                put("ip_cidr", JSONArray().put(if (serverIp.contains(":")) "$serverIp/128" else "$serverIp/32"))
                put("outbound", "direct")
            })
        } else if (serverIsDomain) {
            routeRules.put(JSONObject().apply {
                put("domain", JSONArray().put(profile.server))
                put("outbound", "direct")
            })
        }

        // Always bypass private/LAN subnets
        routeRules.put(JSONObject().apply {
            put("ip_is_private", true)
            put("outbound", "direct")
        })

        route.put("rules", routeRules)
        route.put("final", if (routeThroughProxy) "proxy" else "direct")
        route.put("default_domain_resolver", "local-dns")
        root.put("route", route)

        return root.toString(2)
    }

    /**
     * Converts Hysteria 2 port-hopping specifications such as "20000-50000" or "20000-20010,30000"
     * into sing-box 1.11+ `server_ports` format ("20000:50000", "30000:30000").
     */
    internal fun formatSingBoxServerPorts(mport: String): List<String> {
        val trimmed = mport.trim()
        if (trimmed.isEmpty()) return emptyList()
        val result = mutableListOf<String>()
        for (token in trimmed.split(",")) {
            val part = token.trim()
            if (part.isEmpty()) continue
            val normalized = part.replace('-', ':')
            if (normalized.contains(':')) {
                val bounds = normalized.split(':', limit = 2)
                val start = bounds[0].trim().toIntOrNull() ?: continue
                val end = bounds[1].trim().toIntOrNull() ?: continue
                if (start in 1..65535 && end in 1..65535 && start <= end) {
                    result.add("$start:$end")
                }
            } else {
                val single = normalized.toIntOrNull() ?: continue
                if (single in 1..65535) {
                    result.add("$single:$single")
                }
            }
        }
        return result.distinct()
    }

    private fun buildHysteria2Outbound(profile: VlessProfile): JSONObject {
        return JSONObject().apply {
            put("type", "hysteria2")
            put("tag", "proxy")
            put("server", profile.server)

            val portRanges = formatSingBoxServerPorts(profile.mport)
            if (portRanges.isNotEmpty()) {
                put("server_ports", JSONArray(portRanges))
                put("hop_interval", "30s")
            } else {
                put("server_port", profile.port)
            }

            if (profile.upMbps > 0) {
                put("up_mbps", profile.upMbps)
            }
            if (profile.downMbps > 0) {
                put("down_mbps", profile.downMbps)
            }
            if (profile.password.isNotEmpty()) {
                put("password", profile.password)
            }

            if (profile.obfsType.equals("salamander", ignoreCase = true) && profile.obfsPassword.isNotBlank()) {
                put(
                    "obfs",
                    JSONObject().apply {
                        put("type", "salamander")
                        put("password", profile.obfsPassword)
                    }
                )
            }

            // Hysteria 2 always uses QUIC TLS (without uTLS)
            val tls = JSONObject().apply {
                put("enabled", true)
                put("server_name", profile.sni.ifEmpty { profile.server })
                if (profile.allowInsecure) {
                    put("insecure", true)
                }
                if (profile.alpn.isNotEmpty()) {
                    val alpnList = profile.alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    if (alpnList.isNotEmpty()) {
                        put("alpn", JSONArray(alpnList))
                    }
                }
            }
            put("tls", tls)
        }
    }

    private fun buildVlessOutbound(profile: VlessProfile): JSONObject {
        val proxy = JSONObject().apply {
            put("type", "vless")
            put("tag", "proxy")
            put("server", profile.server)
            put("server_port", profile.port)
            put("uuid", profile.uuid)
        }

        // Flow only applies to TCP/Reality VLESS connections
        val effectiveFlow = when {
            profile.flow.isNotEmpty() -> profile.flow
            profile.security == "reality" && profile.type == "tcp" -> "xtls-rprx-vision"
            else -> ""
        }
        if (effectiveFlow.isNotEmpty()) {
            proxy.put("flow", effectiveFlow)
        }

        // Configure TLS / Reality block
        if (profile.security != "none") {
            val tls = JSONObject().apply {
                put("enabled", true)
                val serverName = profile.sni.ifEmpty { profile.server }
                put("server_name", serverName)
                if (profile.allowInsecure) {
                    put("insecure", true)
                }
                if (profile.alpn.isNotEmpty()) {
                    val alpnList = profile.alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    if (alpnList.isNotEmpty()) {
                        put("alpn", JSONArray(alpnList))
                    }
                }

                val utls = JSONObject().apply {
                    put("enabled", true)
                    put("fingerprint", profile.fp.ifEmpty { "chrome" })
                }
                put("utls", utls)

                if (profile.security == "reality") {
                    val reality = JSONObject().apply {
                        put("enabled", true)
                        put("public_key", profile.pbk)
                        put("short_id", profile.sid)
                    }
                    put("reality", reality)
                }
            }
            proxy.put("tls", tls)
        }

        // Configure transport layer
        when (profile.type) {
            "splithttp", "xhttp" -> {
                val transport = JSONObject().apply {
                    put("type", "splithttp")
                    put("path", profile.path.ifEmpty { "/" })
                    if (profile.host.isNotEmpty()) {
                        put("headers", JSONObject().put("Host", profile.host))
                    }
                }
                proxy.put("transport", transport)
            }
            "grpc" -> {
                val transport = JSONObject().apply {
                    put("type", "grpc")
                    put("service_name", profile.serviceName.ifEmpty { "vless-grpc" })
                }
                proxy.put("transport", transport)
            }
            "ws" -> {
                val transport = JSONObject().apply {
                    put("type", "ws")
                    put("path", profile.path.ifEmpty { "/" })
                    if (profile.host.isNotEmpty()) {
                        put("headers", JSONObject().put("Host", profile.host))
                    }
                }
                proxy.put("transport", transport)
            }
            "httpupgrade" -> {
                val transport = JSONObject().apply {
                    put("type", "httpupgrade")
                    put("path", profile.path.ifEmpty { "/" })
                    if (profile.host.isNotEmpty()) {
                        put("host", profile.host)
                    }
                }
                proxy.put("transport", transport)
            }
        }

        return proxy
    }
}
