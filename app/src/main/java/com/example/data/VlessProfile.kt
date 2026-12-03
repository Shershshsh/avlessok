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
    val uuidEncrypted: String,
    val type: String, // "tcp", "splithttp", "xhttp", "grpc", "ws", "httpupgrade"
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
    val xhttpMode: String = "auto"
) {
    val uuid: String
        get() = KeystoreManager.decrypt(uuidEncrypted)

    val pbk: String
        get() = KeystoreManager.decrypt(pbkEncrypted)

    companion object {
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
            xhttpMode: String = "auto"
        ): VlessProfile {
            return VlessProfile(
                name = name,
                server = server,
                port = port,
                uuidEncrypted = KeystoreManager.encrypt(uuidStr),
                type = type.lowercase(),
                security = security.lowercase(),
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
                xhttpMode = xhttpMode.ifEmpty { "auto" }
            )
        }
    }
}
