package com.coldplay.sshtunnel

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Per-install device key. The private half lives in the Android Keystore and can't be exported.
 * The public half is the "device code" a person sends to whoever prepares a configuration for them.
 * Reinstalling the app or resetting the phone creates a new key, so files made for the old one stop opening.
 */
object DeviceKey {
    private const val ALIAS = "sshtunnel_device"
    private const val PREFIX = "DEV1-"
    private const val TRANSFORM = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
    // Keystore always uses SHA-1 for MGF1, so both sides must say so explicitly.
    val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    const val BAD_CODE = "That device code isn't valid. Ask the other person to copy it again from Settings > This device's code."

    private fun keyPair(): KeyPair {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val priv = ks.getKey(ALIAS, null) as? PrivateKey
        val pub = ks.getCertificate(ALIAS)?.publicKey
        if (priv != null && pub != null) return KeyPair(pub, priv)
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
        gen.initialize(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .build()
        )
        return gen.generateKeyPair()
    }

    /** The code to hand out. It is a public key, so it is safe to send in a chat. */
    fun code(): String =
        PREFIX + Base64.encodeToString(keyPair().public.encoded, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)

    /** Short form for humans to compare, like A1B2-C3D4-E5F6. */
    fun shortId(code: String): String =
        MessageDigest.getInstance("SHA-256").digest(code.filter { !it.isWhitespace() }.toByteArray()).take(6)
            .joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")

    fun publicFrom(code: String): PublicKey {
        val c = code.filter { !it.isWhitespace() }
        if (!c.startsWith(PREFIX) || c.length > 700) throw DeviceBind.Bad(BAD_CODE)
        val key = try {
            KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(Base64.decode(c.removePrefix(PREFIX), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
            )
        } catch (e: Exception) { throw DeviceBind.Bad(BAD_CODE) }
        if ((key as? RSAPublicKey)?.modulus?.bitLength() != 2048) throw DeviceBind.Bad(BAD_CODE)
        return key
    }

    fun wrapKey(k: ByteArray, pub: PublicKey): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, pub, OAEP)
        return c.doFinal(k)
    }

    fun unwrapKey(wrapped: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, keyPair().private, OAEP)
        return c.doFinal(wrapped)
    }
}

/**
 * Outer layer around a normal .sshtun file, so it only opens on one phone.
 *   "SSHD" | version | wrapped-key length (u16) | RSA-OAEP(random 256-bit key) | nonce(12) | AES-256-GCM(inner file)
 * The header is bound in as associated data. The inner file is still protected by the passphrase, so opening
 * needs both: this device and the passphrase.
 */
object DeviceBind {
    class Bad(message: String) : Exception(message)

    private val MAGIC = "SSHD".toByteArray(Charsets.US_ASCII)
    private const val VERSION = 1
    private const val FIXED = 4 + 1 + 2

    fun isBound(d: ByteArray) = d.size > FIXED && d.copyOfRange(0, 4).contentEquals(MAGIC)

    fun wrap(inner: ByteArray, deviceCode: String): ByteArray {
        val pub = DeviceKey.publicFrom(deviceCode)
        val rnd = SecureRandom()
        val k = ByteArray(32).also { rnd.nextBytes(it) }
        val nonce = ByteArray(12).also { rnd.nextBytes(it) }
        try {
            val wrapped = DeviceKey.wrapKey(k, pub)
            val header = ByteBuffer.allocate(FIXED + wrapped.size + 12)
                .put(MAGIC).put(VERSION.toByte()).putShort(wrapped.size.toShort()).put(wrapped).put(nonce).array()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(header)
            return header + c.doFinal(inner)
        } catch (e: GeneralSecurityException) {
            throw Bad("Could not encrypt for that device.")
        } finally {
            k.fill(0)
        }
    }

    fun unwrap(d: ByteArray): ByteArray {
        if (!isBound(d)) throw Bad("The file is damaged.")
        val bb = ByteBuffer.wrap(d)
        bb.position(4)
        if (bb.get().toInt() != VERSION) throw Bad("This file needs a newer version of the app.")
        val wl = bb.short.toInt() and 0xFFFF
        if (wl !in 64..1024 || d.size < FIXED + wl + 12 + 16) throw Bad("The file is damaged.")
        val wrapped = ByteArray(wl).also { bb.get(it) }
        val nonce = ByteArray(12).also { bb.get(it) }
        val headerLen = FIXED + wl + 12
        val k = try {
            DeviceKey.unwrapKey(wrapped)
        } catch (e: Exception) {
            throw Bad("This file was made for a different device. Send the owner this device's code from Settings > This device's code.")
        }
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(d, 0, headerLen)
            return c.doFinal(d, headerLen, d.size - headerLen)
        } catch (e: GeneralSecurityException) {
            throw Bad("The file was changed or damaged.")
        } finally {
            k.fill(0)
        }
    }
}
