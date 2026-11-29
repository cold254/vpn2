package com.coldplay.sshtunnel

import android.util.Base64
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

object CloudFlow { val link = mutableStateOf<String?>(null) }

@Composable
fun CloudImportDialog(initial: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember(initial) { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val connected = VpnState.phase.value != Phase.IDLE
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Import cloud configuration") }, text = {
        Column {
            Text("Importing replaces your current server settings. Disconnect first.")
            OutlinedTextField(link, { link = it }, label = { Text("Cloud link") }, enabled = !busy)
            if (busy) Text("Importing…")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(enabled = !busy && !connected && link.isNotBlank(), onClick = {
            busy = true; error = ""
            scope.launch {
                var token = ""; var claim = ""; var saved = false
                val previous = Store.p.toMap()
                try {
                    token = CloudApi.token(link)
                    val pass = CloudApi.secret(link)
                    val opened = withContext(Dispatchers.IO) {
                        val r = CloudApi.call("claim", JSONObject().put("token", token))
                        claim = r.getString("claim_id")
                        val raw = Base64.decode(r.getString("payload"), Base64.DEFAULT)
                        val o = ConfigFile.open(if (DeviceBind.isBound(raw)) DeviceBind.unwrap(raw) else raw, pass)
                        require(o.expires == 0L || o.expires > System.currentTimeMillis()) { "Configuration expired." }
                        require(o.fields["host"].orEmpty().isNotBlank()) { "Missing server host." }
                        o
                    }
                    check(VpnState.phase.value == Phase.IDLE) { "Disconnect first." }
                    Store.applyImported(opened)
                    try { Store.save(ctx, synchronous = true); saved = true }
                    catch (e: Exception) { Store.p.putAll(previous); throw e }
                    withContext(Dispatchers.IO) { CloudApi.call("complete", CloudApi.reservation(token, claim)) }
                    VpnState.set(Phase.IDLE, "Configuration imported. Tap the dial to connect.")
                    close()
                } catch (e: Exception) {
                    if (!saved && claim.isNotEmpty()) withContext(NonCancellable + Dispatchers.IO) { runCatching { CloudApi.call("cancel", CloudApi.reservation(token, claim)) } }
                    error = if (saved) "Configuration saved, but server confirmation failed. Link status is uncertain." else e.message ?: "Import failed."
                } finally { busy = false }
            }
        }) { Text("Import") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Close") } })
}
