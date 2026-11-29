@file:OptIn(ExperimentalMaterial3Api::class)
package com.coldplay.sshtunnel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun LogTab() {
    val ctx = LocalContext.current
    val lines = AppLog.lines
    val state = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) state.scrollToItem(lines.size - 1) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text("Log", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { AppLog.clear() }) { Text("Clear") }
            if (!Store.isLocked()) {
            OutlinedButton(onClick = {
                ctx.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("log", lines.joinToString("\n")))
            }) { Text("Copy") }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, lines.joinToString("\n"))
                ctx.startActivity(Intent.createChooser(send, "Share log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Share") }
            }
        }
        Panel(Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp)) {
            if (lines.isEmpty()) {
                Text("Nothing logged yet. Connect to see what happens.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(Modifier.fillMaxSize(), state = state) {
                items(lines.toList()) { l ->
                    val bad = l.contains("rror") || l.contains("CHANGED") || l.contains("lost") || l.contains("failed")
                    Text(
                        l, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp,
                        color = if (bad) Ui.Bad else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
fun HelpTab(openChecker: () -> Unit) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Help", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 8.dp))
        HelpBlock(
            "Getting started",
            "Open Settings, then SSH server, and enter your host, port, username and password or key. Choose a tunnel type, then tap the dial on Home."
        )
        HelpBlock(
            "Tunnel types",
            "Direct is plain TCP. HTTP proxy and TLS proxy send a payload first. TLS (stunnel) wraps SSH in TLS. WebSocket modes send an HTTP upgrade and then raw SSH."
        )
        HelpBlock(
            "Payload tags",
            "[host] [port] [host_port] [protocol] [crlf] [cr] [lf] [split] and [netData], which expands to a CONNECT request for your server."
        )
        HelpBlock(
            "Server requirements",
            "SSH must allow TCP forwarding (AllowTcpForwarding yes). For UDP, run badvpn-udpgw on 127.0.0.1:7300 and turn on UDP relay in Advanced."
        )
        HelpBlock(
            "Server identity",
            "The first connection pins the server's key. If you reinstall the server, forget the pinned key in SSH server settings."
        )
        HelpBlock(
            "If it keeps disconnecting",
            "Allow background activity for this app in Android's battery settings (Advanced has a shortcut) and keep notifications on so the status stays visible."
        )
        NavRow("Host Checker", "HTTP, HTTPS, headers, TLS and DNS", openChecker)
        Panel(Modifier.fillMaxWidth()) {
            Text("Developed by Coldplay", style = MaterialTheme.typography.titleLarge.copy(
                brush = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(
                    androidx.compose.ui.graphics.Color(0xFF22D3EE), androidx.compose.ui.graphics.Color(0xFF818CF8), androidx.compose.ui.graphics.Color(0xFFE879F9)))))
            OutlinedButton(onClick = { uri.openUri("https://t.me/Collldplay") }) { Text("Telegram · @Collldplay") }
        }
    }
}

@Composable
private fun HelpBlock(title: String, body: String) {
    Panel(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}
