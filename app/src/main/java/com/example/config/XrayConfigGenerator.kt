package com.example.config

import com.example.data.RoutingRule
import com.example.data.VlessProfile
import org.json.JSONArray
import org.json.JSONObject

object XrayConfigGenerator {

    /**
     * Generates a compliant Xray-core JSON configuration for VLESS XHTTP / SplitHTTP
     * (and other transports if needed), listening on 127.0.0.1:20808 via SOCKS5 for hevtunnel.
     */
    fun generate(
        profile: VlessProfile,
        routingMode: String,
        rules: List<RoutingRule>,
        dnsLeakProtection: Boolean = true,
        blockIpv6: Boolean = true,
        serverIp: String = "",
        hasGeoAssets: Boolean = true,
        effectivePerAppProxy: Boolean? = null,
        localDnsIp: String = ""
    ): String {
        val root = JSONObject()

        // 1. Log
        root.put("log", JSONObject().put("loglevel", "info"))

        val isGlobal = routingMode.equals("GLOBAL", ignoreCase = true)
        val proxyAppRules = rules.filter { it.action == RoutingRule.ACTION_PROXY && it.type == RoutingRule.TYPE_PROCESS }
        val isPerAppProxy = effectivePerAppProxy ?: (!isGlobal && proxyAppRules.isNotEmpty())
        val nonProcessRules = RoutingRule.sortByPrecedence(
            rules.filter { it.type != RoutingRule.TYPE_PROCESS }
        )

        // 2. DNS
        val dns = JSONObject()
        dns.put("queryStrategy", if (blockIpv6) "UseIPv4" else "UseIP")
        if (dnsLeakProtection) {
            // Top-level dns.tag ensures Xray tags internal DoH traffic as "dns-remote" instead of random "xray.system.<uuid>"
            dns.put("tag", "dns-remote")
        }
        val dnsServers = JSONArray()

        val isServerIp = profile.server.matches(Regex("^(\\d{1,3}\\.){3}\\d{1,3}$")) || profile.server.contains(":")
        val cleanLocalDns = localDnsIp.trim()
        if (!isServerIp && profile.server.isNotBlank() && serverIp.isNotBlank()) {
            dns.put("hosts", JSONObject().put(profile.server, serverIp))
        }

        val needsBootstrapDns = dnsLeakProtection && (isGlobal || isPerAppProxy) && !isServerIp && profile.server.isNotBlank()
        if (dnsLeakProtection && (isGlobal || isPerAppProxy)) {
            if (needsBootstrapDns) {
                if (cleanLocalDns.isNotEmpty()) {
                    dnsServers.put(
                        JSONObject().apply {
                            put("address", cleanLocalDns)
                            put("domains", JSONArray().put("full:${profile.server}"))
                            put("skipFallback", true)
                        }
                    )
                }
                dnsServers.put(
                    JSONObject().apply {
                        put("address", "https+local://1.1.1.1/dns-query")
                        put("domains", JSONArray().put("full:${profile.server}"))
                    }
                )
                dnsServers.put(
                    JSONObject().apply {
                        put("address", "8.8.8.8")
                        put("domains", JSONArray().put("full:${profile.server}"))
                        put("skipFallback", true)
                    }
                )
            }
            dnsServers.put(
                JSONObject().apply {
                    put("address", "https://1.1.1.1/dns-query")
                }
            )
            dnsServers.put(
                JSONObject().apply {
                    put("address", "https://8.8.8.8/dns-query")
                }
            )
            dnsServers.put(cleanLocalDns.ifEmpty { "8.8.8.8" })
        } else if (dnsLeakProtection) {
            val proxiedDomains = nonProcessRules
                .filter {
                    it.action == RoutingRule.ACTION_PROXY &&
                        it.type == RoutingRule.TYPE_DOMAIN &&
                        !RoutingRule.isIpOrCidr(it.value)
                }
                .map { "domain:${it.value}" }
                .distinct()
                .toMutableList()
            if (hasGeoAssets) {
                nonProcessRules
                    .filter { it.action == RoutingRule.ACTION_PROXY && it.type == RoutingRule.TYPE_GEOSITE }
                    .map { "geosite:${it.value}" }
                    .distinct()
                    .forEach { proxiedDomains.add(it) }
            }
            if (proxiedDomains.isNotEmpty()) {
                dnsServers.put(
                    JSONObject().apply {
                        put("address", "https://1.1.1.1/dns-query")
                        put("domains", JSONArray(proxiedDomains))
                    }
                )
            }
            if (cleanLocalDns.isNotEmpty()) {
                dnsServers.put(cleanLocalDns)
            }
            dnsServers.put("https+local://8.8.8.8/dns-query")
            dnsServers.put("8.8.8.8")
            dnsServers.put("1.1.1.1")
        } else {
            if (cleanLocalDns.isNotEmpty()) {
                dnsServers.put(cleanLocalDns)
            }
            dnsServers.put("https+local://8.8.8.8/dns-query")
            dnsServers.put("8.8.8.8")
            dnsServers.put("1.1.1.1")
        }
        dns.put("servers", dnsServers)
        root.put("dns", dns)

        // 3. Inbounds (SOCKS5 on localhost:20808 for hevtunnel)
        val inbounds = JSONArray()
        inbounds.put(
            JSONObject().apply {
                put("tag", "socks-in")
                put("listen", "127.0.0.1")
                put("port", 20808)
                put("protocol", "socks")
                put("settings", JSONObject().apply {
                    put("auth", "noauth")
                    put("udp", true)
                    put("ip", "127.0.0.1")
                })
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("routeOnly", true)
                    put("destOverride", JSONArray().apply {
                        put("http")
                        put("tls")
                        put("quic")
                    })
                })
            }
        )
        inbounds.put(
            JSONObject().apply {
                put("tag", "probe-in")
                put("listen", "127.0.0.1")
                put("port", 20809)
                put("protocol", "socks")
                put("settings", JSONObject().apply {
                    put("auth", "noauth")
                    put("udp", false)
                })
            }
        )
        root.put("inbounds", inbounds)

        // 4. Outbounds
        val outbounds = JSONArray()

        val userObj = JSONObject().apply {
            put("id", profile.uuid)
            put("encryption", profile.encryption.trim().ifEmpty { "none" })
            // Flow is only valid for raw TCP Vision, not XHTTP
            if (profile.type == "tcp" && profile.flow.isNotEmpty()) {
                put("flow", profile.flow)
            }
        }

        val streamSettings = JSONObject().apply {
            val network = when (profile.type) {
                "splithttp", "xhttp" -> "xhttp"
                else -> profile.type
            }
            put("network", network)
            put("security", if (profile.security.isEmpty()) "none" else profile.security)

            if (network == "xhttp") {
                put("xhttpSettings", JSONObject().apply {
                    put("path", profile.path.ifEmpty { "/" })
                    put("mode", profile.xhttpMode.ifEmpty { "auto" })
                    if (profile.host.isNotEmpty()) {
                        put("host", profile.host)
                    }
                    if (profile.extra.isNotBlank()) {
                        val parsedExtra = try {
                            JSONObject(profile.extra)
                        } catch (_: Exception) {
                            null
                        }
                        if (parsedExtra != null) {
                            put("extra", parsedExtra)
                        }
                    }
                })
            } else if (network == "ws") {
                put("wsSettings", JSONObject().apply {
                    put("path", profile.path.ifEmpty { "/" })
                    if (profile.host.isNotEmpty()) {
                        put("host", profile.host)
                    }
                })
            } else if (network == "grpc") {
                put("grpcSettings", JSONObject().apply {
                    put("serviceName", profile.serviceName.ifEmpty { "vless-grpc" })
                })
            } else if (network == "httpupgrade") {
                put("httpupgradeSettings", JSONObject().apply {
                    put("path", profile.path.ifEmpty { "/" })
                    if (profile.host.isNotEmpty()) {
                        put("host", profile.host)
                    }
                })
            }

            when (profile.security) {
                "reality" -> {
                    put("realitySettings", JSONObject().apply {
                        put("show", false)
                        put("fingerprint", profile.fp.ifEmpty { "chrome" })
                        put("serverName", profile.sni.ifEmpty { profile.server })
                        put("publicKey", profile.pbk)
                        put("shortId", profile.sid)
                        put("spiderX", profile.spiderX.ifEmpty { "/" })
                        if (profile.pqv.isNotBlank()) {
                            put("mldsa65Verify", profile.pqv.trim())
                        }
                    })
                }
                "tls" -> {
                    put("tlsSettings", JSONObject().apply {
                        put("serverName", profile.sni.ifEmpty { profile.server })
                        put("fingerprint", profile.fp.ifEmpty { "chrome" })
                        if (profile.allowInsecure) {
                            put("allowInsecure", true)
                        }
                        if (profile.alpn.isNotEmpty()) {
                            val alpnList = profile.alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                            if (alpnList.isNotEmpty()) {
                                put("alpn", JSONArray(alpnList))
                            }
                        }
                    })
                }
            }
        }

        val proxyOutbound = JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "vless")
            put("settings", JSONObject().apply {
                put("vnext", JSONArray().put(
                    JSONObject().apply {
                        put("address", profile.server)
                        put("port", profile.port)
                        put("users", JSONArray().put(userObj))
                    }
                ))
            })
            put("streamSettings", streamSettings)
        }

        val directOutbound = JSONObject().apply {
            put("tag", "direct")
            put("protocol", "freedom")
            put("settings", JSONObject())
            put("sockopt", JSONObject().apply {
                put("domainStrategy", if (blockIpv6) "UseIPv4" else "AsIs")
            })
        }

        val blockOutbound = JSONObject().apply {
            put("tag", "block")
            put("protocol", "blackhole")
            put("settings", JSONObject().apply {
                put("response", JSONObject().put("type", "none"))
            })
        }

        val dnsOutbound = JSONObject().apply {
            put("tag", "dns-out")
            put("protocol", "dns")
        }

        // First outbound is default fallback if no rule matches; also add explicit catch-all rule below
        if (isGlobal || isPerAppProxy) {
            outbounds.put(proxyOutbound)
            outbounds.put(directOutbound)
        } else {
            outbounds.put(directOutbound)
            outbounds.put(proxyOutbound)
        }
        outbounds.put(blockOutbound)
        outbounds.put(dnsOutbound)
        root.put("outbounds", outbounds)

        // 5. Routing
        val routingRules = JSONArray()

        // Route in-app diagnostic probes FIRST — before any IP rules, so IPIfNonMatch never resolves probe hosts locally
        routingRules.put(JSONObject().apply {
            put("type", "field")
            put("inboundTag", JSONArray().put("probe-in"))
            put("outboundTag", "proxy")
        })

        // Hijack DNS port 53 from tun2socks -> Xray DNS module
        routingRules.put(JSONObject().apply {
            put("type", "field")
            put("inboundTag", JSONArray().put("socks-in"))
            put("port", "53")
            put("outboundTag", "dns-out")
        })

        // Route remote DoH DNS queries (TCP/443) through proxy, while keeping plain UDP/53 local/bootstrap DNS direct
        if (dnsLeakProtection) {
            routingRules.put(JSONObject().apply {
                put("type", "field")
                put("inboundTag", JSONArray().put("dns-remote"))
                put("port", "443")
                put("outboundTag", "proxy")
            })
            routingRules.put(JSONObject().apply {
                put("type", "field")
                put("inboundTag", JSONArray().put("dns-remote"))
                put("port", "53")
                put("outboundTag", "direct")
            })
        }

        // Block IPv6 if IPv6 leak guard enabled
        if (blockIpv6) {
            routingRules.put(JSONObject().apply {
                put("type", "field")
                put("ip", JSONArray().put("::/0"))
                put("outboundTag", "block")
            })
        }

        // Prevent server loop (by resolved IP or domain fallback)
        if (serverIp.isNotEmpty()) {
            routingRules.put(JSONObject().apply {
                put("type", "field")
                put("ip", JSONArray().put(if (serverIp.contains(":")) "$serverIp/128" else "$serverIp/32"))
                put("outboundTag", "direct")
            })
        } else if (!isServerIp && profile.server.isNotBlank()) {
            routingRules.put(JSONObject().apply {
                put("type", "field")
                put("domain", JSONArray().put("full:${profile.server}"))
                put("outboundTag", "direct")
            })
        }

        // Private LAN bypass
        val privateCidrs = JSONArray().apply {
            put("10.0.0.0/8")
            put("172.16.0.0/12")
            put("192.168.0.0/16")
            put("127.0.0.0/8")
            put("169.254.0.0/16")
        }
        routingRules.put(JSONObject().apply {
            put("type", "field")
            put("ip", privateCidrs)
            put("outboundTag", "direct")
        })

        if (!isGlobal) {
            for (rule in nonProcessRules) {
                val cleanValue = rule.value.trim()
                if (cleanValue.isEmpty()) continue
                val outboundTag = when (rule.action) {
                    RoutingRule.ACTION_PROXY -> "proxy"
                    RoutingRule.ACTION_DIRECT -> "direct"
                    else -> "block"
                }
                when (rule.type) {
                    RoutingRule.TYPE_DOMAIN -> {
                        routingRules.put(JSONObject().apply {
                            put("type", "field")
                            if (RoutingRule.isIpOrCidr(cleanValue)) {
                                put("ip", JSONArray().put(RoutingRule.toCidr(cleanValue)))
                            } else {
                                put("domain", JSONArray().put("domain:$cleanValue"))
                            }
                            put("outboundTag", outboundTag)
                        })
                    }
                    RoutingRule.TYPE_GEOSITE -> if (hasGeoAssets) {
                        routingRules.put(JSONObject().apply {
                            put("type", "field")
                            put("domain", JSONArray().put("geosite:$cleanValue"))
                            put("outboundTag", outboundTag)
                        })
                    }
                    RoutingRule.TYPE_GEOIP -> if (hasGeoAssets) {
                        routingRules.put(JSONObject().apply {
                            put("type", "field")
                            put("ip", JSONArray().put("geoip:$cleanValue"))
                            put("outboundTag", outboundTag)
                        })
                    }
                }
            }
        }

        // Explicit catch-all rule
        routingRules.put(JSONObject().apply {
            put("type", "field")
            put("network", "tcp,udp")
            put("outboundTag", if (isGlobal || isPerAppProxy) "proxy" else "direct")
        })

        root.put("routing", JSONObject().apply {
            put("domainStrategy", "IPIfNonMatch")
            put("rules", routingRules)
        })

        return root.toString(2)
    }
}
