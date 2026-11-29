@file:OptIn(ExperimentalMaterial3Api::class)
package com.coldplay.sshtunnel

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
fun Page(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) { content() }
}

@Composable
fun SettingsTab(open: (String) -> Unit) {
    val ctx = LocalContext.current
    val locked = Store.isLocked()
    val host = Store.p["host"].orEmpty()
    var confirmRemove by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) ImportFlow.uri.value = uri
    }
    Page {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 8.dp))
        SectionLabel("Connection")
        NavRow(
            "SSH server",
            when {
                locked -> Store.p["profileName"].orEmpty().ifBlank { "Locked configuration" }
                host.isBlank() -> "Not set up yet"
                else -> "${Store.p["user"].orEmpty()}@$host:${Store.p["port"].orEmpty()}"
            }
        ) { open("server") }
        NavRow("Tunnel type", if (locked) "Hidden by the owner" else Store.from().label) { open("tunnel") }
        SectionLabel("Share and import")
        NavRow("Share this configuration", if (locked) "Locked configurations can't be shared" else "Encrypted file, protected by a passphrase") { open("export") }
        NavRow("Import a configuration", "Open a .sshtun file") { picker.launch(arrayOf("*/*")) }
        NavRow("This device's code", "Share it so a file opens only on this phone") { open("device") }
        NavRow("Import cloud configuration", "Paste a cloud share link") { CloudFlow.link.value = "" }
        NavRow("Reset configuration", "Clears local connection settings") { confirmRemove = true }
        SectionLabel("Reliability and security")
        NavRow("Advanced", "Reconnect, local proxy access, UDP, battery") { open("advanced") }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove configuration?") },
            text = { Text("Local connection settings will be cleared. Your device identity is preserved. Disconnect before resetting.") },
            confirmButton = {
                TextButton(
                    enabled = VpnState.phase.value == Phase.IDLE,
                    onClick = { Store.clearProfile(); Store.save(ctx); confirmRemove = false; VpnState.set(Phase.IDLE, "Configuration removed") }
                ) { Text(if (VpnState.phase.value == Phase.IDLE) "Remove" else "Disconnect first") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun ServerScreen() {
    val ctx = LocalContext.current
    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) runCatching {
            val text = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
            Store.p["key"] = text; Store.p["useKey"] = "true"; Store.save(ctx)
        }.onFailure { AppLog.add("Could not read key file: ${it.message}") }
    }
    if (Store.isLocked()) { Page { LockedNotice() }; return }
    Page {
        Field("host", "Host or IP address")
        Field("port", "Port", KeyboardType.Number)
        Field("user", "Username")
        val useKey = Store.p["useKey"] == "true"
        Field("pass", if (useKey) "Key passphrase (optional)" else "Password", secret = true)
        SwitchRow("useKey", "Sign in with a private key", "Stored encrypted on this device.")
        if (useKey) {
            OutlinedButton(onClick = { pickKey.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Import key file") }
            Field("key", "Private key (OpenSSH or PEM)", single = false, mono = true)
        }
        HostKeyPanel()
    }
}

@Composable
private fun HostKeyPanel() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val id = "${Store.p["host"].orEmpty().trim()}:${Store.p["port"]?.toIntOrNull() ?: 22}"
    val pinned = remember(id, tick) { HostKeys.pinned(ctx, id) }
    Panel(Modifier.fillMaxWidth()) {
        Text("Server identity", style = MaterialTheme.typography.titleMedium)
        Text(
            if (pinned == null) "The server's key is saved the first time you connect. If it ever changes, the connection is blocked."
            else "Pinned ${pinned.first}\n${pinned.second}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp)
        )
        if (pinned != null) {
            OutlinedButton(onClick = { HostKeys.forget(ctx, id); tick++ }, modifier = Modifier.padding(top = 8.dp)) {
                Text("Forget pinned key")
            }
        }
    }
}

@Composable
fun TunnelScreen() {
    val ctx = LocalContext.current
    val current = Store.from()
    if (Store.isLocked()) { Page { LockedNotice() }; return }
    Page {
        Panel(Modifier.fillMaxWidth()) {
            From.values().forEach { f ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = current == f, onClick = { Store.p["from"] = f.name; Store.save(ctx) })
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(f.label, style = MaterialTheme.typography.titleMedium)
                        Text(f.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (current.usesPayload) {
            SwitchRow("custom", "Custom payload", "Send your own request before SSH starts.")
            if (Store.p["custom"] == "true") {
                Field("payload", "Payload", single = false, mono = true, hint = "Tags: [host] [port] [host_port] [netData] [crlf] [split]")
            }
        }
        if (current == From.HTTP_PROXY || current == From.TLS_PROXY) {
            Field("proxyHost", "Proxy host")
            Field("proxyPort", "Proxy port", KeyboardType.Number)
        }
        if (current.name.contains("TLS")) {
            Field("sni", "SNI (server name)", hint = "Leave empty to use the host. Set a front domain if needed.")
        }
        if (current == From.WS || current == From.WS_TLS) {
            Field("wsHost", "Host header", hint = "Leave empty to use the SNI or host.")
            Field("wsPath", "Path")
            Field("wsHeaders", "Extra headers", single = false, mono = true, hint = "One per line, for example User-Agent: Mozilla/5.0")
        }
    }
}

@Composable
fun AdvancedScreen() {
    val ctx = LocalContext.current
    Page {
        SectionLabel("Reliability")
        SwitchRow("autoReconnect", "Reconnect automatically", "Rebuilds the SSH link after a drop or a network change. The tunnel stays up meanwhile, so nothing leaks.")
        Panel(Modifier.fillMaxWidth()) {
            Text("Battery optimisation", style = MaterialTheme.typography.titleMedium)
            Text(
                "Some phones stop background apps aggressively. Set this app to Unrestricted for a steadier connection.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            OutlinedButton(
                onClick = {
                    runCatching {
                        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                modifier = Modifier.padding(top = 8.dp)
            ) { Text("Open battery settings") }
        }
        SectionLabel("Local proxy")
        Field("localPort", "Local SOCKS5 port", KeyboardType.Number)
        if (!Store.isLocked()) {
            SwitchRow(
                "socksOpen", "Let other apps use the proxy",
                "Off by default: only this app's tunnel can use the local port. Turn on to point other apps at 127.0.0.1 without a password."
            )
        }
        SectionLabel("UDP")
        SwitchRow("udp", "UDP relay", "Carries UDP (QUIC, calls, games) through badvpn-udpgw on your server. Off means UDP is dropped, DNS still works.")
        if (Store.p["udp"] == "true") Field("udpPort", "udpgw port on the server", KeyboardType.Number, hint = "Usually 7300, listening on 127.0.0.1.")
    }
}
