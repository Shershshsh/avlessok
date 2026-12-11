package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.security.KeystoreManager

@Entity(tableName = "vless_profiles")
data class VlessProfile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val server: String,
    val port: Int,
    val uuidEncrypted: String, // VLESS UUID or Hysteria 2 auth password (AES-GCM encrypted)
    val type: String, // VLESS: "tcp", "splithttp", "xhttp", "grpc", "ws", "httpupgrade"; HY2: "quic"
    val security: String, // "reality", "tls", "none"
    val sni: String = "",
    val pbkEncrypted: String = "",
    val sid: String = "",
    val fp: String = "chrome",
    val path: String = "",
    val serviceName: String = "",
    val host: String = "",
    val isSelected: Boolean = false,
    val flow: String = "",
    val alpn: String = "",
    val allowInsecure: Boolean = false,
    val xhttpMode: String = "auto",
    val spiderX: String = "/",
    val extra: String = "",
    val protocol: String = PROTOCOL_VLESS,
    val subscriptionId: Long? = null,
    val obfsType: String = "",
    val obfsPasswordEncrypted: String = "",
    val upMbps: Int = 0,
    val downMbps: Int = 0,
    val mport: String = "",
    val encryption: String = "none",
    val pqv: String = ""
) {
    val uuid: String
        get() = KeystoreManager.decrypt(uuidEncrypted)

    val password: String
        get() = uuid

    val pbk: String
        get() = KeystoreManager.decrypt(pbkEncrypted)

    val obfsPassword: String
        get() = KeystoreManager.decrypt(obfsPasswordEncrypted)

    val isHysteria2: Boolean
        get() = protocol.equals(PROTOCOL_HYSTERIA2, ignoreCase = true)

    val usesXrayCore: Boolean
        get() = !isHysteria2 && (
            type == "xhttp" ||
                type == "splithttp" ||
                pqv.isNotBlank() ||
                (encryption.isNotBlank() && !encryption.equals("none", ignoreCase = true))
            )

    val protocolBadge: String
        get() = if (isHysteria2) "HY2" else type.uppercase()

    val coreEngineLabel: String
        get() = if (usesXrayCore) "Xray" else "sing-box"

    companion object {
        const val PROTOCOL_VLESS = "vless"
        const val PROTOCOL_HYSTERIA2 = "hysteria2"

        fun createSecure(
            name: String,
            server: String,
            port: Int,
            uuidStr: String,
            type: String,
            security: String,
            sni: String = "",
            pbkStr: String = "",
            sid: String = "",
            fp: String = "chrome",
            path: String = "",
            serviceName: String = "",
            host: String = "",
            isSelected: Boolean = false,
            flow: String = "",
            alpn: String = "",
            allowInsecure: Boolean = false,
            xhttpMode: String = "auto",
            spiderX: String = "/",
            extra: String = "",
            protocol: String = PROTOCOL_VLESS,
            subscriptionId: Long? = null,
            obfsType: String = "",
            obfsPasswordStr: String = "",
            upMbps: Int = 0,
            downMbps: Int = 0,
            mport: String = "",
            encryption: String = "none",
            pqv: String = ""
        ): VlessProfile {
            val normalizedProtocol = if (protocol.equals(PROTOCOL_HYSTERIA2, ignoreCase = true)) {
                PROTOCOL_HYSTERIA2
            } else {
                PROTOCOL_VLESS
            }
            return VlessProfile(
                name = name,
                server = server,
                port = port,
                uuidEncrypted = KeystoreManager.encrypt(uuidStr),
                type = if (normalizedProtocol == PROTOCOL_HYSTERIA2) "quic" else type.lowercase(),
                security = if (normalizedProtocol == PROTOCOL_HYSTERIA2) "tls" else security.lowercase(),
                sni = sni,
                pbkEncrypted = if (pbkStr.isNotEmpty()) KeystoreManager.encrypt(pbkStr) else "",
                sid = sid,
                fp = fp,
                path = path,
                serviceName = serviceName,
                host = host,
                isSelected = isSelected,
                flow = flow,
                alpn = alpn,
                allowInsecure = allowInsecure,
                xhttpMode = xhttpMode.ifEmpty { "auto" },
                spiderX = spiderX.ifEmpty { "/" },
                extra = extra,
                protocol = normalizedProtocol,
                subscriptionId = subscriptionId,
                obfsType = obfsType.lowercase().trim(),
                obfsPasswordEncrypted = if (obfsPasswordStr.isNotEmpty()) KeystoreManager.encrypt(obfsPasswordStr) else "",
                upMbps = upMbps.coerceAtLeast(0),
                downMbps = downMbps.coerceAtLeast(0),
                mport = mport.trim(),
                encryption = encryption.trim().ifEmpty { "none" },
                pqv = pqv.trim()
            )
        }
    }
}
