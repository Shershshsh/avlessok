package com.example.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.VlessProfile

@Composable
fun ImportProfileDialog(
    isImporting: Boolean,
    onImport: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var inputText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!isImporting) onDismiss() },
        title = { Text("Импорт VLESS / Подписки") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Вставьте одну или несколько ссылок vless://, Base64-список или URL подписки (https://...).",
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
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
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
                    onValueChange = { inputText = it },
                    placeholder = { Text("vless://... или https://...") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vless_url_input"),
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(8.dp)
                )

                if (isImporting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onImport(inputText) },
                enabled = !isImporting && inputText.isNotBlank(),
                modifier = Modifier.testTag("confirm_import_button")
            ) {
                Text(if (isImporting) "Загрузка..." else "Импортировать")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isImporting
            ) {
                Text("Отмена")
            }
        }
    )
}

@Composable
fun EditProfileDialog(
    profile: VlessProfile,
    onSave: (
        name: String,
        server: String,
        port: Int,
        sni: String,
        path: String,
        xhttpMode: String,
        fp: String,
        sid: String
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(profile) { mutableStateOf(profile.name) }
    var server by remember(profile) { mutableStateOf(profile.server) }
    var portStr by remember(profile) { mutableStateOf(profile.port.toString()) }
    var sni by remember(profile) { mutableStateOf(profile.sni) }
    var path by remember(profile) { mutableStateOf(profile.path) }
    var xhttpMode by remember(profile) { mutableStateOf(profile.xhttpMode.ifEmpty { "auto" }) }
    var fp by remember(profile) { mutableStateOf(profile.fp.ifEmpty { "chrome" }) }
    var sid by remember(profile) { mutableStateOf(profile.sid) }

    val isXhttp = profile.type == "xhttp" || profile.type == "splithttp"
    val parsedPort = portStr.trim().toIntOrNull()
    val isValid = server.isNotBlank() && parsedPort != null && parsedPort in 1..65535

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
                        singleLine = true,
                        modifier = Modifier.weight(2f).testTag("edit_profile_server")
                    )
                    OutlinedTextField(
                        value = portStr,
                        onValueChange = { portStr = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Порт") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("edit_profile_port")
                    )
                }

                OutlinedTextField(
                    value = sni,
                    onValueChange = { sni = it },
                    label = { Text("SNI") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("edit_profile_sni")
                )

                if (isXhttp || profile.type == "ws" || profile.type == "httpupgrade") {
                    OutlinedTextField(
                        value = path,
                        onValueChange = { path = it },
                        label = { Text("Путь (Path)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("edit_profile_path")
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
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("auto", "packet-up", "stream-one").forEach { modeOpt ->
                            FilterChip(
                                selected = xhttpMode == modeOpt,
                                onClick = { xhttpMode = modeOpt },
                                label = { Text(modeOpt, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = fp,
                        onValueChange = { fp = it },
                        label = { Text("Fingerprint") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    if (profile.security == "reality") {
                        OutlinedTextField(
                            value = sid,
                            onValueChange = { sid = it },
                            label = { Text("Short ID") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (parsedPort != null) {
                        onSave(name, server, parsedPort, sni, path, xhttpMode, fp, sid)
                    }
                },
                enabled = isValid,
                modifier = Modifier.testTag("save_profile_edit_button")
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}
