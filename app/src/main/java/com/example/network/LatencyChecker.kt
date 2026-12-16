package com.example.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * Measures direct TCP/UDP-host latency, end-to-end SOCKS5 tunnel round-trip latency, and external exit IP.
 */
object LatencyChecker {

    suspend fun measureLatency(
        serverHost: String,
        serverPort: Int,
        isVpnConnected: Boolean,
        localProxyPort: Int = 20809,
        isUdpProtocol: Boolean = false
    ): Long? = withContext(Dispatchers.IO) {
        if (isVpnConnected) {
            measureViaSocks5(localProxyPort)
        } else {
            measureDirectTcp(serverHost, serverPort, isUdpProtocol = isUdpProtocol)
        }
    }

    fun measureDirectTcp(
        host: String,
        port: Int,
        timeoutMs: Int = 3000,
        isUdpProtocol: Boolean = false
    ): Long? {
        if (host.isBlank() || port !in 1..65535) return null
        val resolvedAddr = resolvePreferredAddress(host) ?: return null
        val socket = Socket()
        val start = System.nanoTime()
        return try {
            socket.connect(InetSocketAddress(resolvedAddr, port), timeoutMs)
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            elapsedMs.coerceAtLeast(1L)
        } catch (e: ConnectException) {
            // For UDP-only protocols (e.g. Hysteria 2), an immediate TCP RST (ECONNREFUSED)
            // still proves the server IP is reachable and reflects true network RTT.
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            val msg = e.message.orEmpty()
            if (isUdpProtocol && (msg.contains("ECONNREFUSED", ignoreCase = true) || msg.contains("refused", ignoreCase = true))) {
                elapsedMs.coerceAtLeast(1L)
            } else {
                null
            }
        } catch (_: Exception) {
            if (isUdpProtocol) {
                try {
                    val reachStart = System.nanoTime()
                    if (resolvedAddr.isReachable(timeoutMs.coerceAtMost(2000))) {
                        ((System.nanoTime() - reachStart) / 1_000_000L).coerceAtLeast(1L)
                    } else {
                        null
                    }
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
        } finally {
            closeQuietly(socket)
        }
    }

    private fun resolvePreferredAddress(host: String): InetAddress? {
        return try {
            val all = InetAddress.getAllByName(host)
            all.firstOrNull { it is Inet4Address } ?: all.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Performs a lightweight SOCKS5 CONNECT + HTTP GET /generate_204 check via local probe inbound,
     * falling back across multiple reliable endpoints (including a direct IPv4 target requiring zero DNS).
     */
    fun measureViaSocks5(
        proxyPort: Int = 20809,
        targetHost: String = "connectivitycheck.gstatic.com",
        targetPort: Int = 80,
        timeoutMs: Int = 5000
    ): Long? {
        val candidates = buildList {
            add(Triple(targetHost, targetPort, "/generate_204"))
            if (!targetHost.equals("cp.cloudflare.com", ignoreCase = true)) {
                add(Triple("cp.cloudflare.com", 80, "/generate_204"))
            }
            if (!targetHost.equals("1.1.1.1", ignoreCase = true)) {
                add(Triple("1.1.1.1", 80, "/cdn-cgi/trace"))
            }
        }
        for ((host, port, path) in candidates) {
            measureSingleSocks5Probe(proxyPort, host, port, path, timeoutMs)?.let { return it }
        }
        return null
    }

    private fun measureSingleSocks5Probe(
        proxyPort: Int,
        targetHost: String,
        targetPort: Int,
        path: String,
        timeoutMs: Int
    ): Long? {
        val start = System.nanoTime()
        val conn = openSocks5TunnelSocket(proxyPort, targetHost, targetPort, timeoutMs) ?: return null
        return try {
            val method = if (path == "/generate_204") "GET" else "HEAD"
            val httpReq = "$method $path HTTP/1.1\r\nHost: $targetHost\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
            conn.out.write(httpReq.toByteArray(StandardCharsets.US_ASCII))
            conn.out.flush()

            val prefix = ByteArray(5)
            val readCount = readExact(conn.input, prefix)
            if (readCount < 5 || String(prefix, StandardCharsets.US_ASCII) != "HTTP/") {
                return null
            }

            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            elapsedMs.coerceAtLeast(1L)
        } catch (_: Exception) {
            null
        } finally {
            closeQuietly(conn.socket)
        }
    }

    data class ExitIpInfo(
        val ip: String,
        val countryCode: String
    )

    suspend fun fetchExitIp(
        localProxyPort: Int = 20809,
        timeoutMs: Int = 3200
    ): ExitIpInfo? = withContext(Dispatchers.IO) {
        fetchPlainIpViaSocks5(
            proxyPort = localProxyPort,
            host = "1.1.1.1",
            path = "/cdn-cgi/trace",
            timeoutMs = timeoutMs,
            parser = ::parseCloudflareTrace
        )
            ?: fetchPlainIpViaSocks5(
                proxyPort = localProxyPort,
                host = "ip-api.com",
                path = "/line/?fields=query,countryCode",
                timeoutMs = timeoutMs,
                parser = ::parseIpApiLineResponse
            )
            ?: fetchPlainIpViaSocks5(
                proxyPort = localProxyPort,
                host = "api.ipify.org",
                path = "/",
                timeoutMs = timeoutMs,
                parser = ::parsePlainIpResponse
            )
            ?: fetchTraceHttpsViaSocks5(localProxyPort, timeoutMs)
    }

    private fun fetchTraceHttpsViaSocks5(proxyPort: Int, timeoutMs: Int): ExitIpInfo? {
        var conn: java.net.HttpURLConnection? = null
        return try {
            val socksProxy = java.net.Proxy(
                java.net.Proxy.Type.SOCKS,
                InetSocketAddress("127.0.0.1", proxyPort)
            )
            val url = java.net.URI("https://1.1.1.1/cdn-cgi/trace").toURL()
            conn = (url.openConnection(socksProxy) as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "vlessok/1.1")
            }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                parseCloudflareTrace(body)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchPlainIpViaSocks5(
        proxyPort: Int,
        host: String,
        path: String,
        timeoutMs: Int,
        parser: (String) -> ExitIpInfo?
    ): ExitIpInfo? {
        val conn = openSocks5TunnelSocket(proxyPort, host, 80, timeoutMs) ?: return null
        return try {
            val httpReq = "GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: curl/8.0\r\nConnection: close\r\n\r\n"
            conn.out.write(httpReq.toByteArray(StandardCharsets.US_ASCII))
            conn.out.flush()

            val responseText = readBoundedUtf8(conn.input, maxBytes = 16_384)
            val body = responseText.substringAfter("\r\n\r\n", responseText)
            parser(body)
        } catch (_: Exception) {
            null
        } finally {
            closeQuietly(conn.socket)
        }
    }

    private fun readBoundedUtf8(input: BufferedInputStream, maxBytes: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(2048)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val read = input.read(buf, 0, toRead)
            if (read == -1) break
            out.write(buf, 0, read)
            total += read
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private data class Socks5Connection(
        val socket: Socket,
        val input: BufferedInputStream,
        val out: OutputStream
    )

    private fun parseIpv4Bytes(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0..3) {
            val num = parts[i].toIntOrNull() ?: return null
            if (num !in 0..255) return null
            out[i] = num.toByte()
        }
        return out
    }

    private fun openSocks5TunnelSocket(
        proxyPort: Int,
        targetHost: String,
        targetPort: Int,
        timeoutMs: Int
    ): Socks5Connection? {
        val ipv4Bytes = parseIpv4Bytes(targetHost)
        val hostBytes = targetHost.toByteArray(StandardCharsets.US_ASCII)
        if (ipv4Bytes == null && (hostBytes.isEmpty() || hostBytes.size > 255)) return null

        val socket = Socket()
        return try {
            socket.soTimeout = timeoutMs
            socket.connect(InetSocketAddress("127.0.0.1", proxyPort), timeoutMs)
            val out = socket.getOutputStream()
            val input = BufferedInputStream(socket.getInputStream())

            // SOCKS5 Greeting: version 5, 1 auth method (no auth = 0x00)
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()

            val authResp = ByteArray(2)
            if (readExact(input, authResp) != 2 || authResp[0] != 0x05.toByte() || authResp[1] != 0x00.toByte()) {
                closeQuietly(socket)
                return null
            }

            // SOCKS5 CONNECT request: ATYP = 0x01 for IPv4 literal, ATYP = 0x03 for domain name
            val req = if (ipv4Bytes != null) {
                ByteArray(4 + 4 + 2).apply {
                    this[0] = 0x05
                    this[1] = 0x01
                    this[2] = 0x00
                    this[3] = 0x01
                    System.arraycopy(ipv4Bytes, 0, this, 4, 4)
                    this[8] = ((targetPort shr 8) and 0xFF).toByte()
                    this[9] = (targetPort and 0xFF).toByte()
                }
            } else {
                ByteArray(4 + 1 + hostBytes.size + 2).apply {
                    this[0] = 0x05
                    this[1] = 0x01
                    this[2] = 0x00
                    this[3] = 0x03
                    this[4] = hostBytes.size.toByte()
                    System.arraycopy(hostBytes, 0, this, 5, hostBytes.size)
                    this[5 + hostBytes.size] = ((targetPort shr 8) and 0xFF).toByte()
                    this[6 + hostBytes.size] = (targetPort and 0xFF).toByte()
                }
            }
            out.write(req)
            out.flush()

            val header = ByteArray(4)
            if (readExact(input, header) != 4 || header[1] != 0x00.toByte()) {
                closeQuietly(socket)
                return null
            }
            when (header[3].toInt() and 0xFF) {
                0x01 -> readExact(input, ByteArray(4 + 2))
                0x04 -> readExact(input, ByteArray(16 + 2))
                0x03 -> {
                    val lenByte = input.read()
                    if (lenByte > 0) readExact(input, ByteArray(lenByte + 2))
                }
            }

            Socks5Connection(socket, input, out)
        } catch (_: Exception) {
            closeQuietly(socket)
            null
        }
    }

    fun parseCloudflareTrace(response: String): ExitIpInfo? {
        var ip = ""
        var loc = ""
        response.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.startsWith("ip=")) {
                ip = line.substringAfter("ip=").trim()
            } else if (line.startsWith("loc=")) {
                loc = line.substringAfter("loc=").trim()
            }
        }
        return if (ip.isNotEmpty() && looksLikeIp(ip)) ExitIpInfo(ip = ip, countryCode = loc) else null
    }

    fun parseIpApiLineResponse(body: String): ExitIpInfo? {
        val lines = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val ipIndex = lines.indexOfFirst { looksLikeIp(it) }
        if (ipIndex == -1) return null
        val ip = lines[ipIndex]
        val cc = lines.getOrNull(ipIndex + 1)
            ?.takeIf { it.length in 2..3 && it.all { ch -> ch.isLetter() } }
            ?: ""
        return ExitIpInfo(ip = ip, countryCode = cc.uppercase())
    }

    fun parsePlainIpResponse(body: String): ExitIpInfo? {
        val candidate = body.lineSequence()
            .map { it.trim() }
            .firstOrNull { looksLikeIp(it) }
            ?: return null
        return ExitIpInfo(ip = candidate, countryCode = "")
    }

    fun looksLikeIp(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
            return true
        }
        return value.contains(":") &&
            value.length >= 2 &&
            value.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }
    }

    private fun readExact(input: BufferedInputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read == -1) break
            offset += read
        }
        return offset
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }
}
