package com.coldplay.sshtunnel

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.net.*
import javax.net.ssl.HttpsURLConnection

@Composable
fun HostCheckerScreen() {
    var hosts by remember { mutableStateOf("") }
    var scheme by remember { mutableStateOf("HTTPS") }
    var mode by remember { mutableStateOf("Header") }
    var method by remember { mutableStateOf("HEAD") }
    var result by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val running = job != null
    Page {
        Text("Check hosts you are authorized to test.")
        OutlinedTextField(hosts, { hosts = it }, label = { Text("Hosts, one per line") }, minLines = 5, modifier = Modifier.fillMaxWidth(), enabled = !running)
        Row { listOf("HTTP", "HTTPS").forEach { v -> TextButton(onClick = { scheme = v }, enabled = !running) { Text(if (scheme == v) "✓ $v" else v) } } }
        Row { listOf("HEAD", "GET", "OPTIONS").forEach { v -> TextButton(onClick = { method = v }, enabled = !running) { Text(if (method == v) "✓ $v" else v) } } }
        listOf("Header", "SNI Info", "IP Address", "CDN Finder").forEach { v ->
            Row { RadioButton(selected = mode == v, onClick = { mode = v }, enabled = !running); Text(v, modifier = Modifier.padding(top = 12.dp)) }
        }
        Button(enabled = !running && hosts.isNotBlank(), onClick = {
            val list = hosts.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(100)
            val protocol = scheme.lowercase(); val check = mode; val verb = method
            result = ""
            job = scope.launch {
                try {
                    list.forEachIndexed { i, host ->
                        val output = withContext(Dispatchers.IO) { runCatching { checkHost(host, protocol, check, verb) }.getOrElse { "Error: ${it.message}" } }
                        result += "${i + 1}/${list.size} $host\n$output\n\n"
                    }
                } finally { job = null }
            }
        }) { Text("Check all (max 100)") }
        Row {
            OutlinedButton(onClick = { job?.cancel() }, enabled = running) { Text("Stop") }
            OutlinedButton(onClick = { ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Host results", result)) }, enabled = result.isNotEmpty()) { Text("Copy") }
            OutlinedButton(onClick = { result = "" }, enabled = !running) { Text("Clear") }
        }
        Text(result)
    }
}

private fun checkHost(input: String, scheme: String, mode: String, method: String): String {
    val url = URL("$scheme://${input.substringAfter("://")}")
    require(url.host.isNotBlank() && url.userInfo == null) { "Invalid host" }
    if (mode == "IP Address") return InetAddress.getAllByName(url.host).joinToString("\n") { it.hostAddress.orEmpty() }
    require(mode != "SNI Info" || scheme == "https") { "Select HTTPS for TLS information" }
    val c = url.openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 8000; c.readTimeout = 8000; c.instanceFollowRedirects = false; c.requestMethod = method
        val start = System.nanoTime(); val status = c.responseCode
        val headers = c.headerFields.entries.joinToString("\n") { "${it.key ?: "Status"}: ${it.value.joinToString(", ")}" }
        val base = "HTTP $status · ${(System.nanoTime() - start) / 1000000} ms"
        return when (mode) {
            "SNI Info" -> { val tls = c as HttpsURLConnection; "$base\nHost: ${url.host}\nCipher: ${tls.cipherSuite}\n${tls.serverCertificates.joinToString("\n") { (it as? java.security.cert.X509Certificate)?.subjectX500Principal?.name.orEmpty() }}" }
            "CDN Finder" -> { val h = headers.lowercase(); val provider = when { "cf-ray" in h -> "Cloudflare"; "x-amz-cf-id" in h -> "CloudFront"; "akamai" in h -> "Akamai"; "fastly" in h -> "Fastly"; else -> "Unknown" }; "$base\nLikely CDN: $provider\n$headers" }
            else -> "$base\n$headers"
        }
    } finally { c.disconnect() }
}
