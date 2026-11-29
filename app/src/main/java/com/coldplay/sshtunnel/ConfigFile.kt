package com.coldplay.sshtunnel

import android.content.Context
import android.net.Uri
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted, shareable configuration file (.sshtun).
 *
 * Layout:  header (40 bytes, authenticated) | AES-256-GCM ciphertext + 16-byte tag
 *   header = "SSHT" | version | kdf id | memory KiB (u32) | iterations | lanes | salt(16) | nonce(12)
 *
 * - Key: Argon2id (memory-hard, so guessing a passphrase is slow and expensive) -> 256-bit key.
 * - Cipher: AES-256-GCM. The whole header is bound in as associated data, so any change to the file,
 *   including the KDF settings, makes decryption fail.
 * - Everything, including the name, lock flag and expiry, is inside the ciphertext. Nothing is readable
 *   without the passphrase. The plaintext is padded to a multiple of 1 KiB so the size says little.
 * - Salt and nonce are random per file, so the same configuration never encrypts to the same bytes twice.
 */
object ConfigFile {
    class Bad(message: String) : Exception(message)

    data class Opened(val name: String, val locked: Boolean, val expires: Long, val fields: Map<String, String>)

    const val EXTENSION = "sshtun"
    const val MIN_PASSPHRASE = 10

    /** Only these fields travel in a file. Device-local settings (local port, proxy sharing) never do, and unknown keys are ignored on import. */
    val SHARED = listOf(
        "host", "port", "user", "pass", "useKey", "key", "from", "custom", "payload", "sni",
        "proxyHost", "proxyPort", "wsHost", "wsPath", "wsHeaders", "udp", "udpPort", "autoReconnect"
    )

    private val MAGIC = "SSHT".toByteArray(Charsets.US_ASCII)
    private const val VERSION = 1
    private const val KDF_ARGON2ID = 1
    private const val HEADER_LEN = 4 + 1 + 1 + 4 + 1 + 1 + 16 + 12
    private const val MEM_KIB = 65536
    private const val ITERATIONS = 3
    private const val LANES = 2
    private const val MAX_FILE = 64 * 1024
    private const val MAX_VALUE = 20000

    private fun derive(passphrase: String, salt: ByteArray, memKib: Int, iterations: Int, lanes: Int): ByteArray {
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt).withIterations(iterations).withMemoryAsKB(memKib).withParallelism(lanes)
            .build()
        val gen = Argon2BytesGenerator()
        gen.init(params)
        val pw = passphrase.toByteArray(Charsets.UTF_8)
        val key = ByteArray(32)
        gen.generateBytes(pw, key)
        pw.fill(0)
        return key
    }

    /** Slow by design (about a second on a phone). Call off the main thread. */
    fun seal(passphrase: String, name: String, locked: Boolean, expires: Long, fields: Map<String, String>): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val nonce = ByteArray(12).also { rnd.nextBytes(it) }

        val json = JSONObject()
            .put("v", 1).put("name", name).put("locked", locked).put("expires", expires)
            .put("created", System.currentTimeMillis())
            .put("fields", JSONObject(fields))
        val raw = json.toString().toByteArray(Charsets.UTF_8)
        val padded = raw.copyOf(((raw.size + 1023) / 1024) * 1024)
        java.util.Arrays.fill(padded, raw.size, padded.size, 0x20)   // trailing spaces are ignored by the JSON parser

        val header = ByteBuffer.allocate(HEADER_LEN)
            .put(MAGIC).put(VERSION.toByte()).put(KDF_ARGON2ID.toByte())
            .putInt(MEM_KIB).put(ITERATIONS.toByte()).put(LANES.toByte())
            .put(salt).put(nonce).array()

        val key = derive(passphrase, salt, MEM_KIB, ITERATIONS, LANES)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(header)
            return header + c.doFinal(padded)
        } finally {
            key.fill(0); raw.fill(0); padded.fill(0)
        }
    }

    fun open(data: ByteArray, passphrase: String): Opened {
        if (data.size < HEADER_LEN + 16 || !data.copyOfRange(0, 4).contentEquals(MAGIC)) {
            throw Bad("This isn't a configuration file from this app.")
        }
        val bb = ByteBuffer.wrap(data)
        bb.position(4)
        val version = bb.get().toInt(); val kdf = bb.get().toInt()
        if (version != VERSION || kdf != KDF_ARGON2ID) throw Bad("This file needs a newer version of the app.")
        val mem = bb.int; val iterations = bb.get().toInt() and 0xFF; val lanes = bb.get().toInt() and 0xFF
        // Bounds stop a crafted file from asking for absurd memory or time.
        if (mem !in 8192..262144 || iterations !in 1..10 || lanes !in 1..8) throw Bad("The file is damaged.")
        val salt = ByteArray(16).also { bb.get(it) }
        val nonce = ByteArray(12).also { bb.get(it) }
        val header = data.copyOfRange(0, HEADER_LEN)

        val key = derive(passphrase, salt, mem, iterations, lanes)
        val plain = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(header)
            c.doFinal(data, HEADER_LEN, data.size - HEADER_LEN)
        } catch (e: GeneralSecurityException) {
            throw Bad("Wrong passphrase, or the file was changed.")
        } finally {
            key.fill(0)
        }
        try {
            val o = JSONObject(String(plain, Charsets.UTF_8))
            val src = o.getJSONObject("fields")
            val fields = HashMap<String, String>()
            for (k in SHARED) if (src.has(k)) {
                val v = src.getString(k)
                if (v.length > MAX_VALUE) throw Bad("The file is damaged.")
                fields[k] = v
            }
            return Opened(o.optString("name", "Imported configuration"), o.optBoolean("locked", false), o.optLong("expires", 0L), fields)
        } catch (e: Bad) {
            throw e
        } catch (e: Exception) {
            throw Bad("The file is damaged.")
        } finally {
            plain.fill(0)
        }
    }

    fun readLimited(ctx: Context, uri: Uri): ByteArray {
        val input = ctx.contentResolver.openInputStream(uri) ?: throw Bad("Could not open that file.")
        return input.use { s ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_FILE) throw Bad("That file is too large to be a configuration.")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }
}
