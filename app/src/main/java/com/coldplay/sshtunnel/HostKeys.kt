package com.coldplay.sshtunnel

import android.content.Context
import android.util.Base64
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.MessageDigest
import java.security.PublicKey

/** Trust-on-first-use storage for SSH host keys, keyed by "host:port". */
object HostKeys {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("hostkeys", 0)

    fun fingerprint(key: PublicKey): String {
        val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
        val digest = MessageDigest.getInstance("SHA-256").digest(blob)
        return "SHA256:" + Base64.encodeToString(digest, Base64.NO_WRAP or Base64.NO_PADDING)
    }

    /** Returns (key type, fingerprint) or null when nothing is pinned yet. */
    fun pinned(ctx: Context, id: String): Pair<String, String>? =
        sp(ctx).getString(id, null)?.split(" ", limit = 2)?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    fun pin(ctx: Context, id: String, type: String, fp: String) {
        sp(ctx).edit().putString(id, "$type $fp").apply()
    }

    fun forget(ctx: Context, id: String) {
        sp(ctx).edit().remove(id).apply()
    }
}

class PinningVerifier(private val ctx: Context, private val hide: Boolean = false) : HostKeyVerifier {
    /** Set when a pinned key did not match; the service treats this as fatal (no auto-retry). */
    @Volatile var mismatch = false

    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
        val id = "$hostname:$port"
        val fp = HostKeys.fingerprint(key)
        val known = HostKeys.pinned(ctx, id)
        return when {
            known == null -> {
                HostKeys.pin(ctx, id, KeyType.fromKey(key).toString(), fp)
                AppLog.add("New server key pinned: $fp")
                true
            }
            known.second == fp -> true
            else -> {
                mismatch = true
                AppLog.add(if (hide) "HOST KEY CHANGED. Pinned ${known.second}, server sent $fp" else "HOST KEY CHANGED for $id. Pinned ${known.second}, server sent $fp")
                false
            }
        }
    }

    /** Tells sshj to prefer the key type we pinned, so a server offering several types stays consistent. */
    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> =
        HostKeys.pinned(ctx, "$hostname:$port")?.let { listOf(it.first) } ?: emptyList()
}
