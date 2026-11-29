package com.coldplay.sshtunnel

import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

object CloudApi {
    private const val BASE = "https://vpn.playsmarty.uk"
    private val tokenPattern = Regex("[A-Za-z0-9_-]{43}")
    fun newSecret(): String = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }.let {
        Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
    fun secret(link: String): String {
        val key = Uri.parse(link.trim()).encodedFragment.orEmpty()
        require(tokenPattern.matches(key)) { "Cloud link is missing its encryption key. Ask the sender for a new link." }
        return key
    }
    fun token(link: String): String {
        val u = Uri.parse(link.trim())
        require(u.scheme == "https" && u.encodedAuthority == "vpn.playsmarty.uk" && u.pathSegments.size == 2 && u.pathSegments[0] == "c") { "Invalid cloud link." }
        return u.pathSegments[1].also { require(tokenPattern.matches(it)) { "Invalid cloud token." } }
    }
    fun call(action: String, body: JSONObject): JSONObject {
        val c = URL("$BASE/api/config/$action").openConnection() as HttpsURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 20000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = c.responseCode
            if (status != 200) error(when(status) {
                404 -> "Configuration unavailable or expired."
                409 -> "Configuration busy or reservation expired."
                429 -> "Too many requests. Try again later."
                else -> "Cloud request failed (HTTP $status)."
            })
            val bytes = c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
                while (true) { val n = input.read(buf); if (n < 0) break; require(out.size() + n <= 1500000); out.write(buf, 0, n) }
                out.toByteArray()
            }
            return JSONObject(String(bytes, Charsets.UTF_8))
        } finally { c.disconnect() }
    }
    fun publish(bytes: ByteArray) = call("publish", JSONObject().put("payload", Base64.encodeToString(bytes, Base64.NO_WRAP)))
    fun reservation(token: String, claim: String) = JSONObject().put("token", token).put("claim_id", claim)
}
