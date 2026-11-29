package com.coldplay.sshtunnel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
fun DeviceScreen() {
    val ctx = LocalContext.current
    val code = remember { runCatching { DeviceKey.code() }.getOrNull() }
    var note by remember { mutableStateOf<String?>(null) }
    Page {
        Panel(Modifier.fillMaxWidth()) {
            Text("This device's code", style = MaterialTheme.typography.titleMedium)
            Text(
                "Send this code to whoever prepares a configuration for you. A file made with it opens only on this phone, and only with its passphrase. " +
                    "The code is a public key, so it is safe to send in a chat.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            if (code == null) {
                Text("This phone could not create a device key.", modifier = Modifier.padding(top = 8.dp))
            } else {
                val deviceId = DeviceKey.shortId(code)
                Text("ID  $deviceId", fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                    Button(onClick = {
                        ctx.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("device ID", deviceId))
                        note = "Device ID copied."
                    }) { Text("Copy ID") }
                    OutlinedButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, deviceId)
                        ctx.startActivity(Intent.createChooser(send, "Share device ID").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text("Share ID") }
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
            }
        }
        Text(
            "Reinstalling the app or resetting the phone creates a new code, and files made for the old one stop opening.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp)
        )
    }
}
