@file:OptIn(ExperimentalMaterial3Api::class)
package com.coldplay.sshtunnel

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.SecureRandom

/** Set by the Import row, or by MainActivity when the user opens a .sshtun file from another app. */
object ImportFlow {
    val uri = mutableStateOf<Uri?>(null)
}

/** 20 random characters from an alphabet without look-alikes: 100 bits, shown as XXXXX-XXXXX-XXXXX-XXXXX. */
private fun generatePassphrase(): String {
    val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val r = SecureRandom()
    return (0 until 20).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("").chunked(5).joinToString("-")
}

@Composable
fun LockedNotice() {
    val ctx = LocalContext.current
    var cleared by remember { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        Text("Locked configuration", style = MaterialTheme.typography.titleMedium)
        Text(
            "The owner hid the server details and turned off editing and sharing. You can still connect. " +
                "To use your own server, remove this configuration in Settings.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp)
        )
        OutlinedButton(
            onClick = {
                HostKeys.forget(ctx, "${Store.p["host"].orEmpty().trim()}:${Store.p["port"]?.toIntOrNull() ?: 22}")
                cleared = true
            },
            modifier = Modifier.padding(top = 8.dp)
        ) { Text(if (cleared) "Pinned server key cleared" else "Forget pinned server key") }
    }
}

@Composable
fun ExportScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var lock by remember { mutableStateOf(false) }
    var days by remember { mutableStateOf(0) }
    var device by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var cloudLink by remember { mutableStateOf("") }
    var management by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<ByteArray?>(null) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val data = pending; pending = null
        if (uri != null && data != null) {
            runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(data) } }
                .onSuccess { message = "Saved. Send the passphrase separately from the file." }
                .onFailure { message = "Could not save the file." }
        }
    }

    if (Store.isLocked()) {
        Page { Panel(Modifier.fillMaxWidth()) { Text("This configuration is locked, so it can't be shared again.") } }
        return
    }

    fun fileName() = name.trim().replace(Regex("[^A-Za-z0-9._-]+"), "_").take(40).ifBlank { "config" } + "." + ConfigFile.EXTENSION

    fun encryptThen(action: (ByteArray) -> Unit) {
        if (busy) return
        scope.launch {
            busy = true; message = null
            val expiry = if (days > 0) System.currentTimeMillis() + days * 86_400_000L else 0L
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val sealed = ConfigFile.seal(pass, name.trim().ifBlank { "Shared configuration" }, lock, expiry, Store.exportFields())
                    if (device.isBlank()) sealed else DeviceBind.wrap(sealed, device)
                }
            }
            busy = false
            result.onSuccess(action).onFailure { message = "Could not encrypt the file: ${it.message}" }
        }
    }

    val ready = pass.length >= ConfigFile.MIN_PASSPHRASE && !busy

    Page {
        Field0(name, "Name for this configuration (optional)") { name = it }
        OutlinedTextField(
            value = pass, onValueChange = { pass = it }, label = { Text("File export passphrase") }, singleLine = true,
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            supportingText = {
                Text(
                    if (pass.length < ConfigFile.MIN_PASSPHRASE) "Only needed for file export, not cloud sharing. At least ${ConfigFile.MIN_PASSPHRASE} characters."
                    else "Share this separately from the file, never in the same chat."
                )
            },
            shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { pass = generatePassphrase(); show = true }) { Text("Generate a strong one") }
            TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") }
        }

        Panel(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Lock the configuration", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "The person who imports it can connect, but can't see or change the server details, and can't share it again.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.material3.Switch(checked = lock, onCheckedChange = { lock = it })
            }
        }

        Text("Expires after", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Never" to 0, "1 day" to 1, "7 days" to 7, "30 days" to 30, "90 days" to 90).forEach { (label, d) ->
                FilterChip(selected = days == d, onClick = { days = d }, label = { Text(label) })
            }
        }

        Field0(device, "Device code (optional)") { device = it }
        Text(
            "Paste the code from the other person's Settings > This device's code. The file will then open only on their phone.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Button(
            enabled = ready, modifier = Modifier.fillMaxWidth(),
            onClick = {
                encryptThen { bytes ->
                    val dir = File(ctx.cacheDir, "exports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                    val f = File(dir, fileName()); f.writeBytes(bytes)
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                    val send = Intent(Intent.ACTION_SEND).setType("application/octet-stream")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    send.clipData = ClipData.newRawUri("", uri)
                    ctx.startActivity(Intent.createChooser(send, "Share configuration").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    message = "Send the passphrase separately from the file."
                }
            }
        ) { Text(if (busy) "Encrypting…" else "Share file") }
        OutlinedButton(
            enabled = ready, modifier = Modifier.fillMaxWidth(),
            onClick = { encryptThen { bytes -> pending = bytes; saver.launch(fileName()) } }
        ) { Text("Save to device") }

        Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
            val fields = Store.exportFields()
            val expiry = if (days > 0) System.currentTimeMillis() + days * 86_400_000L else 0L
            busy = true; message = null
            scope.launch {
                try {
                    val secret = CloudApi.newSecret()
                    val result = withContext(Dispatchers.IO) {
                        val sealed = ConfigFile.seal(secret, name.trim().ifBlank { "Shared configuration" }, lock, expiry, fields)
                        CloudApi.publish(if (device.isBlank()) sealed else DeviceBind.wrap(sealed, device))
                    }
                    cloudLink = result.getString("share_url") + "#" + secret
                    management = result.getString("manage_token")
                    message = "Published. Link expires in 30 minutes. Share only with the intended recipient; no passphrase needed."
                } catch (e: Exception) { message = e.message ?: "Publish failed." }
                finally { busy = false }
            }
        }) { Text("Publish cloud configuration") }
        if (cloudLink.isNotEmpty()) {
            OutlinedButton(enabled = !busy, onClick = {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, cloudLink), "Share cloud link"))
            }) { Text("Share cloud link") }
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { CloudApi.call("revoke", org.json.JSONObject().put("token", CloudApi.token(cloudLink)).put("manage_token", management)) }
                        cloudLink = ""; management = ""; message = "Cloud link revoked."
                    } catch (e: Exception) { message = e.message }
                    finally { busy = false }
                }
            }) { Text("Revoke cloud link") }
        }

        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

    }
}

@Composable
private fun Field0(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun ImportDialog(uri: Uri, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<ByteArray?>(null) }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf<ConfigFile.Opened?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(uri) {
        val r = withContext(Dispatchers.IO) { runCatching { ConfigFile.readLimited(ctx, uri).let { raw -> if (DeviceBind.isBound(raw)) DeviceBind.unwrap(raw) else raw } } }
        r.onSuccess { data = it }.onFailure { error = it.message ?: "Could not read that file." }
    }

    fun unlock() {
        val bytes = data ?: return
        scope.launch {
            busy = true; error = null
            val r = withContext(Dispatchers.Default) { runCatching { ConfigFile.open(bytes, pass) } }
            busy = false
            r.onSuccess { o ->
                if (o.expires > 0 && System.currentTimeMillis() > o.expires) error = "This configuration expired on ${fmtDate(o.expires)}."
                else opened = o
            }.onFailure { error = (it as? ConfigFile.Bad)?.message ?: "Could not open the file." }
        }
    }

    val o = opened
    val connected = VpnState.phase.value != Phase.IDLE
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (o == null) "Import configuration" else o.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (o == null) {
                    Text("Enter the passphrase you were given.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = pass, onValueChange = { pass = it }, label = { Text("Passphrase") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), enabled = !busy && data != null,
                        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    if (o.locked) Text("Locked: server details stay hidden, and it can't be edited or shared again.")
                    else Text("Server: ${o.fields["user"].orEmpty()}@${o.fields["host"].orEmpty()}:${o.fields["port"].orEmpty()}")
                    if (o.expires > 0) Text("Expires: ${fmtDate(o.expires)}")
                    Text(
                        if (connected) "Disconnect first, then import." else "Importing replaces your current server settings.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                error?.let { Text(it, color = Ui.Bad, style = MaterialTheme.typography.bodySmall) }
                if (busy) Text("Decrypting…", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (o == null) {
                TextButton(enabled = !busy && data != null && pass.isNotEmpty(), onClick = { unlock() }) { Text("Unlock") }
            } else {
                TextButton(
                    enabled = !connected,
                    onClick = {
                        Store.applyImported(o); Store.save(ctx)
                        AppLog.add("Configuration imported")
                        VpnState.set(Phase.IDLE, "Configuration imported. Tap the dial to connect.")
                        onClose()
                    }
                ) { Text("Import") }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } }
    )
}
