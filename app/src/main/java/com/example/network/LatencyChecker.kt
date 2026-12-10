package com.example.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * Measures direct TCP latency, end-to-end SOCKS5 tunnel round-trip latency, and external exit IP.
 */
object LatencyChecker {

    suspend fun measureLatency(
        serverHost: String,
        serverPort: Int,
        isVpnConnected: Boolean,
        localProxyPort: Int = 20809
    ): Long? = withContext(Dispatchers.IO) {
        if (isVpnConnected) {
            measureViaSocks5(localProxyPort)
        } else {
            measureDirectTcp(serverHost, serverPort)
        }
    }

    fun measureDirectTcp(host: String, port: Int, timeoutMs: Int = 3000): Long? {
        if (host.isBlank() || port !in 1..65535) return null
        val socket = Socket()
        return try {
            val start = System.nanoTime()
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            elapsedMs.coerceAtLeast(1L)
        } catch (_: Exception) {
            null
        } finally {
            closeQuietly(socket)
        }
    }

    /**
     * Performs a lightweight SOCKS5 CONNECT + HTTP HEAD /generate_204 check via local probe inbound,
     * falling back to a secondary probe host if the primary endpoint does not answer.
     */
    fun measureViaSocks5(
        proxyPort: Int = 20809,
        targetHost: String = "cp.cloudflare.com",
        targetPort: Int = 80,
        timeoutMs: Int = 4000
    ): Long? {
        measureSingleSocks5Probe(proxyPort, targetHost, targetPort, timeoutMs)?.let { return it }
        if (!targetHost.equals("connectivitycheck.gstatic.com", ignoreCase = true)) {
            return measureSingleSocks5Probe(proxyPort, "connectivitycheck.gstatic.com", 80, timeoutMs)
        }
        return null
    }

    private fun measureSingleSocks5Probe(
        proxyPort: Int,
        targetHost: String,
        targetPort: Int,
        timeoutMs: Int
    ): Long? {
        val start = System.nanoTime()
        val conn = openSocks5TunnelSocket(proxyPort, targetHost, targetPort, timeoutMs) ?: return null
        return try {
            val httpReq = "HEAD /generate_204 HTTP/1.1\r\nHost: $targetHost\r\nConnection: close\r\n\r\n"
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
        timeoutMs: Int = 6000
    ): ExitIpInfo? = withContext(Dispatchers.IO) {
        fetchTraceHttpsViaSocks5(localProxyPort, timeoutMs)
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
                setRequestProperty("User-Agent", "vlessok/1.0")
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

            val responseText = conn.input.bufferedReader(StandardCharsets.UTF_8).readText()
            val body = responseText.substringAfter("\r\n\r\n", responseText)
            parser(body)
        } catch (_: Exception) {
            null
        } finally {
            closeQuietly(conn.socket)
        }
    }

    private data class Socks5Connection(
        val socket: Socket,
        val input: BufferedInputStream,
        val out: OutputStream
    )

    private fun openSocks5TunnelSocket(
        proxyPort: Int,
        targetHost: String,
        targetPort: Int,
        timeoutMs: Int
    ): Socks5Connection? {
        val hostBytes = targetHost.toByteArray(StandardCharsets.US_ASCII)
        if (hostBytes.isEmpty() || hostBytes.size > 255) return null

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

            // SOCKS5 CONNECT request with domain name (ATYP = 0x03)
            val req = ByteArray(4 + 1 + hostBytes.size + 2)
            req[0] = 0x05
            req[1] = 0x01
            req[2] = 0x00
            req[3] = 0x03
            req[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
            req[5 + hostBytes.size] = ((targetPort shr 8) and 0xFF).toByte()
            req[6 + hostBytes.size] = (targetPort and 0xFF).toByte()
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
