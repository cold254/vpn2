package com.coldplay.sshtunnel

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf

enum class From(val label: String, val usesPayload: Boolean, val hint: String) {
    DIRECT("Direct", true, "Plain TCP to the SSH port."),
    HTTP_PROXY("HTTP proxy", true, "Sends your payload through an HTTP proxy first."),
    TLS_PROXY("TLS proxy", true, "TLS to a proxy, then your payload."),
    TLS_STUNNEL("TLS (stunnel)", false, "SSH wrapped in TLS, for example stunnel on port 443."),
    WS("WebSocket", false, "HTTP upgrade, then raw SSH. No TLS."),
    WS_TLS("WebSocket (TLS)", false, "HTTP upgrade inside TLS, then raw SSH.")
}

/** Thrown when a shared configuration has passed its expiry date. Fatal: the service does not retry. */
class ConfigExpiredException(message: String) : Exception(message)

object Store {
    /** Fields that are encrypted at rest. */
    private val secret = setOf("pass", "key")
    @Volatile private var loaded = false

    private val defaults: Map<String, String> = mapOf(
        "host" to "", "port" to "22", "user" to "", "pass" to "", "key" to "", "useKey" to "false",
        "from" to "DIRECT", "custom" to "false",
        "payload" to "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
        "sni" to "", "proxyHost" to "", "proxyPort" to "8080", "wsHost" to "", "wsPath" to "/", "wsHeaders" to "",
        "localPort" to "1080", "socksOpen" to "false", "autoReconnect" to "true",
        "udp" to "false", "udpPort" to "7300",
        // Set when a configuration was imported from a shared file.
        "locked" to "false", "expires" to "0", "profileName" to ""
    )

    val p = mutableStateMapOf(*defaults.toList().toTypedArray())

    fun load(ctx: Context) {
        val sp = ctx.getSharedPreferences("profile", 0)
        p.keys.toList().forEach { k ->
            sp.getString(k, null)?.let { p[k] = if (k in secret) Vault.decrypt(it) else it }
        }
        loaded = true
    }

    fun ensureLoaded(ctx: Context) { if (!loaded) load(ctx) }

    fun save(ctx: Context, synchronous: Boolean = false) {
        val e = ctx.getSharedPreferences("profile", 0).edit()
        p.forEach { (k, v) -> e.putString(k, if (k in secret) Vault.encrypt(v) else v) }
        if (synchronous) check(e.commit()) { "Could not save configuration." } else e.apply()
    }

    fun from(): From = runCatching { From.valueOf(p["from"] ?: "") }.getOrDefault(From.DIRECT)

    // ---------------------------------------------------------------- sharing and locking

    fun isLocked(): Boolean = p["locked"] == "true"

    fun expiresAt(): Long = p["expires"]?.toLongOrNull() ?: 0L

    fun expiredMessage(): String? {
        val e = expiresAt()
        return if (e > 0 && System.currentTimeMillis() > e) "This configuration expired on ${fmtDate(e)}." else null
    }

    /** What goes into a shared file. A key is only included when key sign-in is actually on. */
    fun exportFields(): Map<String, String> =
        ConfigFile.SHARED.associateWith { k -> if (k == "key" && p["useKey"] != "true") "" else p[k].orEmpty() }

    /** Replaces the shared fields with an imported configuration. Device-local settings are left alone. */
    fun applyImported(o: ConfigFile.Opened) {
        ConfigFile.SHARED.forEach { k -> p[k] = o.fields[k] ?: defaults[k].orEmpty() }
        p["locked"] = o.locked.toString(); p["expires"] = o.expires.toString(); p["profileName"] = o.name
    }

    fun clearProfile() {
        ConfigFile.SHARED.forEach { k -> p[k] = defaults[k].orEmpty() }
        p["locked"] = "false"; p["expires"] = "0"; p["profileName"] = ""
    }

    fun config(): TunnelConfig {
        fun g(k: String) = p[k] ?: ""
        val f = from()
        val locked = isLocked()
        val custom = g("custom") == "true" && f.usesPayload
        val proxy = f == From.HTTP_PROXY || f == From.TLS_PROXY
        val transport = when (f) {
            From.DIRECT -> if (custom) Transport.PAYLOAD else Transport.DIRECT
            From.HTTP_PROXY, From.TLS_PROXY -> Transport.PAYLOAD
            From.TLS_STUNNEL -> Transport.DIRECT
            From.WS, From.WS_TLS -> Transport.WEBSOCKET
        }
        return TunnelConfig(
            host = g("host").trim(), port = g("port").toIntOrNull() ?: 22, user = g("user").trim(), pass = g("pass"),
            transport = transport, tls = f == From.TLS_PROXY || f == From.TLS_STUNNEL || f == From.WS_TLS,
            sni = g("sni").trim(), proxyHost = if (proxy) g("proxyHost").trim() else "",
            proxyPort = g("proxyPort").toIntOrNull() ?: 8080,
            payload = if (custom) g("payload") else "[netData][crlf][crlf]",
            wsHost = g("wsHost").trim(), wsPath = g("wsPath").trim(), wsHeaders = g("wsHeaders"),
            key = if (g("useKey") == "true") g("key") else "", localPort = g("localPort").toIntOrNull() ?: 1080,
            autoReconnect = g("autoReconnect") != "false",
            socksOpen = g("socksOpen") == "true" && !locked,   // a locked configuration never exposes its tunnel to other apps
            udp = g("udp") == "true", udpPort = g("udpPort").toIntOrNull() ?: 7300,
            locked = locked, expiresAt = expiresAt()
        )
    }
}
