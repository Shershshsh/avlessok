package com.example.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.VlessProfile
import com.example.network.SubscriptionFetcher
import com.example.parser.VlessUrlParser
import org.json.JSONObject

data class ProfileEditForm(
    val name: String,
    val server: String,
    val port: Int,
    val uuid: String,
    val type: String,
    val security: String,
    val sni: String,
    val pbk: String,
    val path: String,
    val host: String,
    val serviceName: String,
    val xhttpMode: String,
    val fp: String,
    val sid: String,
    val flow: String,
    val alpn: String,
    val allowInsecure: Boolean,
    val spiderX: String = "/",
    val extra: String = "",
    val protocol: String = VlessProfile.PROTOCOL_VLESS,
    val obfsType: String = "",
    val obfsPassword: String = "",
    val upMbps: Int = 0,
    val downMbps: Int = 0,
    val mport: String = "",
    val encryption: String = "none",
    val pqv: String = ""
)

@Composable
fun ImportProfileDialog(
    isImporting: Boolean,
    errorMessage: String? = null,
    onClearError: () -> Unit = {},
    onImport: (String) -> Unit,
    onImportWithSubName: ((String, String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var inputText by remember { mutableStateOf("") }
    var subscriptionName by remember { mutableStateOf("") }
    val isSubUrl = remember(inputText) { SubscriptionFetcher.isSubscriptionUrl(inputText) }

    AlertDialog(
        onDismissRequest = { if (!isImporting) onDismiss() },
        title = { Text("Импорт ключей / Подписки") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Вставьте vless://, hysteria2://, hy2://, URL подписки или даже целое сообщение с ключами — ссылки найдутся автоматически.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = clipboard.primaryClip
                        val clipText = if (clip != null && clip.itemCount > 0) {
                            clip.getItemAt(0).coerceToText(context)?.toString()?.trim().orEmpty()
                        } else ""
                        if (clipText.isNotEmpty()) {
                            inputText = clipText
                            onClearError()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("paste_clipboard_button"),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentPaste,
                        contentDescription = "Вставить из буфера",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Вставить из буфера обмена", fontSize = 12.sp)
                }

                OutlinedTextField(
                    value = inputText,
                    onValueChange = {
                        inputText = it
                        if (errorMessage != null) onClearError()
                    },
                    placeholder = { Text("vless://... • hy2://... • https://...") },
                    isError = errorMessage != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vless_url_input"),
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(8.dp)
                )

                if (isSubUrl) {
                    OutlinedTextField(
                        value = subscriptionName,
                        onValueChange = { subscriptionName = it },
                        label = { Text("Название подписки (опционально)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("subscription_name_input"),
                        shape = RoundedCornerShape(8.dp)
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("import_error_text")
                    )
                }

                if (isImporting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (onImportWithSubName != null) {
                        onImportWithSubName(inputText, subscriptionName)
                    } else {
                        onImport(inputText)
                    }
                },
                enabled = !isImporting && inputText.isNotBlank(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_import_button")
            ) {
                Text(if (isImporting) "Загрузка..." else "Импортировать")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isImporting,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Отмена")
            }
        }
    )
}

@Composable
fun EditProfileDialog(
    profile: VlessProfile,
    onSave: (ProfileEditForm) -> Unit,
    onDismiss: () -> Unit
) {
    var protocol by remember(profile) { mutableStateOf(profile.protocol.ifEmpty { VlessProfile.PROTOCOL_VLESS }) }
    var name by remember(profile) { mutableStateOf(profile.name) }
    var server by remember(profile) { mutableStateOf(profile.server) }
    var portStr by remember(profile) { mutableStateOf(profile.port.toString()) }
    var uuid by remember(profile) { mutableStateOf(profile.uuid) }
    var type by remember(profile) { mutableStateOf(profile.type.ifEmpty { "tcp" }) }
    var security by remember(profile) { mutableStateOf(profile.security.ifEmpty { "none" }) }
    var sni by remember(profile) { mutableStateOf(profile.sni) }
    var pbk by remember(profile) { mutableStateOf(profile.pbk) }
    var path by remember(profile) { mutableStateOf(profile.path) }
    var host by remember(profile) { mutableStateOf(profile.host) }
    var serviceName by remember(profile) { mutableStateOf(profile.serviceName) }
    var xhttpMode by remember(profile) { mutableStateOf(profile.xhttpMode.ifEmpty { "auto" }) }
    var fp by remember(profile) { mutableStateOf(profile.fp.ifEmpty { "chrome" }) }
    var sid by remember(profile) { mutableStateOf(profile.sid) }
    var flow by remember(profile) { mutableStateOf(profile.flow) }
    var alpn by remember(profile) { mutableStateOf(profile.alpn) }
    var allowInsecure by remember(profile) { mutableStateOf(profile.allowInsecure) }
    var spiderX by remember(profile) { mutableStateOf(profile.spiderX.ifEmpty { "/" }) }
    var extra by remember(profile) { mutableStateOf(profile.extra) }
    var obfsType by remember(profile) { mutableStateOf(profile.obfsType) }
    var obfsPassword by remember(profile) { mutableStateOf(profile.obfsPassword) }
    var upMbpsStr by remember(profile) { mutableStateOf(if (profile.upMbps > 0) profile.upMbps.toString() else "") }
    var downMbpsStr by remember(profile) { mutableStateOf(if (profile.downMbps > 0) profile.downMbps.toString() else "") }
    var mport by remember(profile) { mutableStateOf(profile.mport) }
    var encryption by remember(profile) { mutableStateOf(profile.encryption.ifEmpty { "none" }) }
    var pqv by remember(profile) { mutableStateOf(profile.pqv) }

    val isHysteria2 = protocol == VlessProfile.PROTOCOL_HYSTERIA2
    val isXhttp = !isHysteria2 && (type == "xhttp" || type == "splithttp")
    val parsedPort = portStr.trim().toIntOrNull()
    val isPortValid = parsedPort != null && parsedPort in 1..65535
    val isAuthValid = if (isHysteria2) uuid.isNotBlank() else VlessUrlParser.isValidUuid(uuid)
    val isPbkValid = isHysteria2 || security != "reality" || pbk.isNotBlank()
    val isObfsValid = !isHysteria2 || obfsType != "salamander" || obfsPassword.isNotBlank()
    val isMportValid = !isHysteria2 || VlessUrlParser.isValidMport(mport)
    val isExtraValid = remember(extra, isXhttp) {
        if (!isXhttp || extra.isBlank()) {
            true
        } else {
            runCatching { JSONObject(extra.trim()) }.isSuccess
        }
    }
    val isValid = server.isNotBlank() && isPortValid && isAuthValid && isPbkValid && isObfsValid && isMportValid && isExtraValid

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Редактировать профиль") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Протокол",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val cobaltChipColors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = !isHysteria2,
                        onClick = {
                            protocol = VlessProfile.PROTOCOL_VLESS
                            if (type == "quic") type = "tcp"
                        },
                        label = { Text("VLESS", fontSize = 11.sp) },
                        colors = cobaltChipColors,
                        modifier = Modifier.testTag("edit_protocol_vless")
                    )
                    FilterChip(
                        selected = isHysteria2,
                        onClick = {
                            protocol = VlessProfile.PROTOCOL_HYSTERIA2
                            type = "quic"
                            security = "tls"
                        },
                        label = { Text("Hysteria 2", fontSize = 11.sp) },
                        colors = cobaltChipColors,
                        modifier = Modifier.testTag("edit_protocol_hysteria2")
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("edit_profile_name")
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = server,
                        onValueChange = { server = it },
                        label = { Text("Сервер") },
                        isError = server.isBlank(),
                        singleLine = true,
                        modifier = Modifier.weight(2f).testTag("edit_profile_server")
                    )
                    OutlinedTextField(
                        value = portStr,
                        onValueChange = { portStr = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Порт") },
                        isError = !isPortValid,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("edit_profile_port")
                    )
                }

                OutlinedTextField(
                    value = uuid,
                    onValueChange = { uuid = it },
                    label = { Text(if (isHysteria2) "Пароль (auth)" else "UUID") },
                    isError = !isAuthValid,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("edit_profile_uuid")
                )

                if (isHysteria2) {
                    OutlinedTextField(
                        value = mport,
                        onValueChange = { mport = it },
                        label = { Text("Port Hopping / mport (опционально)") },
                        placeholder = { Text("20000-50000") },
                        isError = !isMportValid,
                        supportingText = if (!isMportValid) {
                            { Text("Формат: 20000-50000 или 20000-30000,40000", fontSize = 11.sp) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("edit_profile_mport")
                    )

                    Text(
                        text = "Обфускация",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = obfsType.isBlank(),
                            onClick = {
                                obfsType = ""
                                obfsPassword = ""
                            },
                            label = { Text("Нет", fontSize = 11.sp) },
                            colors = cobaltChipColors,
                            modifier = Modifier.testTag("edit_obfs_none")
                        )
                        FilterChip(
                            selected = obfsType == "salamander",
                            onClick = { obfsType = "salamander" },
                            label = { Text("Salamander", fontSize = 11.sp) },
                            colors = cobaltChipColors,
                            modifier = Modifier.testTag("edit_obfs_salamander")
                        )
                    }

                    if (obfsType == "salamander") {
                        OutlinedTextField(
                            value = obfsPassword,
                            onValueChange = { obfsPassword = it },
                            label = { Text("Salamander Password") },
                            isError = !isObfsValid,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("edit_profile_obfs_password")
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = upMbpsStr,
                            onValueChange = { upMbpsStr = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Up Mbps") },
                            placeholder = { Text("Авто") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("edit_profile_up_mbps")
                        )
                        OutlinedTextField(
                            value = downMbpsStr,
                            onValueChange = { downMbpsStr = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Down Mbps") },
                            placeholder = { Text("Авто") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("edit_profile_down_mbps")
                        )
                    }

                    OutlinedTextField(
                        value = sni,
                        onValueChange = { sni = it },
                        label = { Text("SNI") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("edit_profile_sni")
                    )

                    OutlinedTextField(
                        value = alpn,
                        onValueChange = { alpn = it },
                        label = { Text("ALPN (опционально, напр. h3)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Разрешить allowInsecure (самоподписанный TLS)", fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Switch(
                            checked = allowInsecure,
                            onCheckedChange = { allowInsecure = it }
                        )
                    }
                } else {
                    Text(
                        text = "Транспорт",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("tcp", "xhttp", "ws", "grpc", "httpupgrade").forEach { transportOpt ->
                            val selected = type == transportOpt || (transportOpt == "xhttp" && type == "splithttp")
                            FilterChip(
                                selected = selected,
                                onClick = { type = transportOpt },
                                label = { Text(transportOpt.uppercase(), fontSize = 11.sp) },
                                colors = cobaltChipColors
                            )
                        }
                    }

                    Text(
                        text = "Безопасность",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("reality", "tls", "none").forEach { secOpt ->
                            FilterChip(
                                selected = security == secOpt,
                                onClick = { security = secOpt },
                                label = { Text(secOpt.uppercase(), fontSize = 11.sp) },
                                colors = cobaltChipColors
                            )
                        }
                    }

                    if (security != "none") {
                        OutlinedTextField(
                            value = sni,
                            onValueChange = { sni = it },
                            label = { Text("SNI") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("edit_profile_sni")
                        )
                    }

                    if (security == "reality") {
                        OutlinedTextField(
                            value = pbk,
                            onValueChange = { pbk = it },
                            label = { Text("Public Key (pbk)") },
                            isError = !isPbkValid,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("edit_profile_pbk")
                        )
                    }

                    if (isXhttp || type == "ws" || type == "httpupgrade") {
                        OutlinedTextField(
                            value = path,
                            onValueChange = { path = it },
                            label = { Text("Путь (Path)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("edit_profile_path")
                        )
                        OutlinedTextField(
                            value = host,
                            onValueChange = { host = it },
                            label = { Text("Host заголовок (опционально)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("edit_profile_host")
                        )
                    }

                    if (type == "grpc") {
                        OutlinedTextField(
                            value = serviceName,
                            onValueChange = { serviceName = it },
                            label = { Text("gRPC Service Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (isXhttp) {
                        Text(
                            text = "Режим XHTTP",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("auto", "packet-up", "stream-up", "stream-one").forEach { modeOpt ->
                                FilterChip(
                                    selected = xhttpMode == modeOpt,
                                    onClick = { xhttpMode = modeOpt },
                                    label = { Text(modeOpt, fontSize = 11.sp) },
                                    colors = cobaltChipColors
                                )
                            }
                        }

                        OutlinedTextField(
                            value = extra,
                            onValueChange = { extra = it },
                            label = { Text("XHTTP Extra JSON (опционально)") },
                            placeholder = { Text("{\"noGRPCHeader\":true}") },
                            isError = !isExtraValid,
                            supportingText = if (!isExtraValid) {
                                { Text("Ожидается корректный JSON-объект { ... }", fontSize = 11.sp) }
                            } else null,
                            minLines = 1,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth().testTag("edit_profile_extra")
                        )
                    }

                    if (type == "tcp" && security != "none") {
                        OutlinedTextField(
                            value = flow,
                            onValueChange = { flow = it },
                            label = { Text("Flow (напр. xtls-rprx-vision)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (security != "none") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = fp,
                                onValueChange = { fp = it },
                                label = { Text("Fingerprint") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            if (security == "reality") {
                                OutlinedTextField(
                                    value = sid,
                                    onValueChange = { sid = it },
                                    label = { Text("Short ID") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                OutlinedTextField(
                                    value = alpn,
                                    onValueChange = { alpn = it },
                                    label = { Text("ALPN") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        if (security == "reality") {
                            OutlinedTextField(
                                value = spiderX,
                                onValueChange = { spiderX = it },
                                label = { Text("SpiderX (spx)") },
                                placeholder = { Text("/") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("edit_profile_spx")
                            )
                            OutlinedTextField(
                                value = pqv,
                                onValueChange = { pqv = it },
                                label = { Text("ML-DSA-65 Verify / pqv (опционально)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("edit_profile_pqv")
                            )
                        }
                    }

                    OutlinedTextField(
                        value = encryption,
                        onValueChange = { encryption = it },
                        label = { Text("VLESS Encryption (обычно none)") },
                        placeholder = { Text("none") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("edit_profile_encryption")
                    )

                    if (security == "tls") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Разрешить allowInsecure", fontSize = 12.sp)
                            Switch(
                                checked = allowInsecure,
                                onCheckedChange = { allowInsecure = it }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (parsedPort != null) {
                        onSave(
                            ProfileEditForm(
                                name = name,
                                server = server,
                                port = parsedPort,
                                uuid = uuid,
                                type = if (isHysteria2) "quic" else type,
                                security = if (isHysteria2) "tls" else security,
                                sni = sni,
                                pbk = pbk,
                                path = path,
                                host = host,
                                serviceName = serviceName,
                                xhttpMode = xhttpMode,
                                fp = fp,
                                sid = sid,
                                flow = flow,
                                alpn = alpn,
                                allowInsecure = allowInsecure,
                                spiderX = spiderX,
                                extra = extra,
                                protocol = protocol,
                                obfsType = if (isHysteria2) obfsType else "",
                                obfsPassword = if (isHysteria2 && obfsType == "salamander") obfsPassword else "",
                                upMbps = if (isHysteria2) upMbpsStr.toIntOrNull() ?: 0 else 0,
                                downMbps = if (isHysteria2) downMbpsStr.toIntOrNull() ?: 0 else 0,
                                mport = if (isHysteria2) mport.trim() else "",
                                encryption = if (isHysteria2) "none" else encryption.trim().ifEmpty { "none" },
                                pqv = if (!isHysteria2 && security == "reality") pqv.trim() else ""
                            )
                        )
                    }
                },
                enabled = isValid,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("save_profile_edit_button")
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Отмена")
            }
        }
    )
}
