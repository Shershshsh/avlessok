package com.example.vpn

enum class TunnelWarningCode {
    REALITY_HANDSHAKE,
    AUTH_REJECTED,
    TLS_HANDSHAKE,
    SERVER_UNREACHABLE
}

data class TunnelHealthWarning(
    val code: TunnelWarningCode,
    val title: String,
    val message: String,
    val rawDetail: String = ""
)

object TunnelHealthClassifier {

    fun classifyLogLine(rawLine: String): TunnelHealthWarning? {
        val line = rawLine.trim()
        if (line.isEmpty()) return null
        val lower = line.lowercase()

        if (lower.contains("reality: processed invalid connection") ||
            lower.contains("reality: invalid") ||
            lower.contains("reality:") && lower.contains("failed")
        ) {
            return TunnelHealthWarning(
                code = TunnelWarningCode.REALITY_HANDSHAKE,
                title = "Сбой рукопожатия REALITY",
                message = "Сервер отклонил REALITY-соединение. Проверьте параметры ключа (pbk, sid, pqv, sni) или переимпортируйте профиль.",
                rawDetail = line
            )
        }

        if (lower.contains("invalid user") ||
            lower.contains("authentication failed") ||
            lower.contains("bad authentication") ||
            lower.contains("401 unauthorized") ||
            lower.contains("403 forbidden")
        ) {
            return TunnelHealthWarning(
                code = TunnelWarningCode.AUTH_REJECTED,
                title = "Сервер отклонил авторизацию",
                message = "Проверьте UUID, пароль профиля, параметр encryption или обновите подписку.",
                rawDetail = line
            )
        }

        if (lower.contains("x509:") ||
            lower.contains("tls: handshake failure") ||
            lower.contains("tls: failed to verify") ||
            lower.contains("remote error: tls:")
        ) {
            return TunnelHealthWarning(
                code = TunnelWarningCode.TLS_HANDSHAKE,
                title = "Ошибка TLS-рукопожатия",
                message = "Не удалось проверить TLS-сертификат сервера. Проверьте SNI или настройку allowInsecure.",
                rawDetail = line
            )
        }

        val isOutboundDialError = lower.contains("proxy/vless") ||
            lower.contains("splithttp") ||
            lower.contains("hysteria") ||
            lower.contains("outbound/")
        if (isOutboundDialError && (
                lower.contains("connection refused") ||
                    lower.contains("no route to host") ||
                    lower.contains("network is unreachable") ||
                    lower.contains("i/o timeout") ||
                    lower.contains("failed to dial")
                )
        ) {
            return TunnelHealthWarning(
                code = TunnelWarningCode.SERVER_UNREACHABLE,
                title = "Сервер VPN не отвечает",
                message = "Не удалось достучаться до сервера VPN. Проверьте интернет, адрес/порт или выберите другой узел.",
                rawDetail = line
            )
        }

        return null
    }
}
