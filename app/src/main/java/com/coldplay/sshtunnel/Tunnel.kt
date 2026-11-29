package com.coldplay.sshtunnel

import android.util.Base64
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.io.Serializable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class Transport { DIRECT, PAYLOAD, WEBSOCKET }

data class TunnelConfig(
    val host: String, val port: Int, val user: String, val pass: String,
    val transport: Transport = Transport.DIRECT,
    val tls: Boolean = false, val sni: String = "",
    val proxyHost: String = "", val proxyPort: Int = 80,
    val payload: String = "", val wsHost: String = "", val wsPath: String = "/", val wsHeaders: String = "",
    val key: String = "", val localPort: Int = 1080,
    val autoReconnect: Boolean = true, val socksOpen: Boolean = false,
    val udp: Boolean = false, val udpPort: Int = 7300,
    val locked: Boolean = false, val expiresAt: Long = 0L
) : Serializable {
    /** For a locked configuration, removes server names from text before it is shown or logged. */
    fun redact(s: String): String {
        if (!locked) return s
        var r = s
        listOf(host, proxyHost, sni, wsHost).filter { it.isNotBlank() }.forEach { r = r.replace(it, "•••") }
        return r.replace(Regex("""\b\d{1,3}(\.\d{1,3}){3}\b"""), "•••")   // resolved IPs in network errors
    }
}

/** Builds the carrier connection (TCP -> optional TLS/SNI -> optional payload or WS upgrade) that SSH then runs over. */
object TunnelConnector {
    private const val SETUP_TIMEOUT_MS = 15000

    /** [onRaw] receives the plain TCP socket before it connects, so a caller can abort a hanging setup. */
    fun open(c: TunnelConfig, onRaw: (Socket) -> Unit): Pair<Socket, PushbackInputStream> {
        val th = c.proxyHost.ifBlank { c.host }
        val tp = if (c.proxyHost.isBlank()) c.port else c.proxyPort
        val raw = Socket()
        onRaw(raw)
        var s: Socket = raw
        try {
            raw.connect(InetSocketAddress(th, tp), SETUP_TIMEOUT_MS)
            raw.tcpNoDelay = true; raw.keepAlive = true
            raw.soTimeout = SETUP_TIMEOUT_MS   // a silent proxy must not hang the setup forever
            AppLog.add(if (c.locked) "TCP connected" else "TCP connected to $th:$tp")
            if (c.tls) {
                // SNI = c.sni (may be a front domain). Cert chain is validated; hostname is not checked.
                val t = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, c.sni.ifBlank { th }, tp, true) as SSLSocket
                t.startHandshake(); s = t; AppLog.add(if (c.locked) "TLS handshake OK" else "TLS handshake OK (SNI ${c.sni.ifBlank { th }})")
            }
            val inp = PushbackInputStream(s.getInputStream(), 8)
            val out = s.getOutputStream()
            when (c.transport) {
                Transport.DIRECT -> {}
                Transport.PAYLOAD -> { AppLog.add("Sending payload"); send(out, expand(c.payload, c)); check(inp) }
                Transport.WEBSOCKET -> {
                    AppLog.add("Sending WebSocket upgrade")
                    val key = Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
                    val host = c.wsHost.ifBlank { c.sni.ifBlank { th } }
                    val extra = c.wsHeaders.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
                        .joinToString("") { "$it\r\n" }
                    send(out, "GET ${c.wsPath.ifBlank { "/" }} HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\n" +
                        "Connection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n$extra\r\n")
                    check(inp)
                }
            }
            s.soTimeout = 0
            return s to inp
        } catch (e: Exception) { runCatching { raw.close() }; throw e }
    }

    private fun expand(p: String, c: TunnelConfig) = p
        .replace("[netData]", "CONNECT ${c.host}:${c.port} HTTP/1.0")
        .replace("[host_port]", "${c.host}:${c.port}").replace("[host]", c.host).replace("[port]", c.port.toString())
        .replace("[protocol]", "HTTP/1.1").replace("[crlf]", "\r\n").replace("[cr]", "\r").replace("[lf]", "\n")
        .replace("\\r", "\r").replace("\\n", "\n")

    private fun send(out: OutputStream, text: String) {
        text.split("[split]").forEachIndexed { i, part ->
            if (i > 0) Thread.sleep(300)
            out.write(part.toByteArray(Charsets.ISO_8859_1)); out.flush()
        }
    }

    /** Reads the HTTP response head (101 / 2xx accepted). If the server sent the SSH banner directly, leaves it unread. */
    private fun check(inp: PushbackInputStream) {
        val first = ByteArray(4); var n = 0
        while (n < 4) { val r = inp.read(first, n, 4 - n); if (r < 0) throw IOException("Connection closed"); n += r }
        if (String(first, Charsets.ISO_8859_1) == "SSH-") { inp.unread(first); AppLog.add("SSH banner received"); return }
        val sb = StringBuilder(String(first, Charsets.ISO_8859_1))
        while (!sb.endsWith("\r\n\r\n")) {
            val b = inp.read(); if (b < 0) throw IOException("Closed during response")
            sb.append(b.toChar()); if (sb.length > 16384) throw IOException("Response too long")
        }
        val line = sb.lineSequence().first(); AppLog.add("Server replied: $line")
        val code = line.split(" ").getOrNull(1)?.toIntOrNull()
        if (code == null || code !in 100..299) throw IOException("Server replied: $line")
    }
}

private class WatchedIn(private val i: InputStream, private val onDead: () -> Unit) : InputStream() {
    override fun read(): Int = try { i.read().also { if (it < 0) onDead() } } catch (e: IOException) { onDead(); throw e }
    override fun read(b: ByteArray, off: Int, len: Int): Int =
        try { i.read(b, off, len).also { if (it < 0) onDead() } } catch (e: IOException) { onDead(); throw e }
    override fun available(): Int = i.available()
    override fun close() = i.close()
}

private class WatchedOut(private val o: OutputStream, private val onDead: () -> Unit) : OutputStream() {
    override fun write(b: Int) = try { o.write(b) } catch (e: IOException) { onDead(); throw e }
    override fun write(b: ByteArray, off: Int, len: Int) = try { o.write(b, off, len) } catch (e: IOException) { onDead(); throw e }
    override fun flush() = try { o.flush() } catch (e: IOException) { onDead(); throw e }
    override fun close() = o.close()
}

/**
 * Socket whose connect() performs the whole carrier handshake, so sshj just sees a normal stream.
 * [dead] flips as soon as a read hits EOF or any read/write fails, which is how the service notices a lost link.
 */
class TunnelSocket(private val cfg: TunnelConfig, private val onRaw: (Socket) -> Unit) : Socket() {
    private var s: Socket? = null
    private var inp: InputStream? = null
    private var out: OutputStream? = null
    @Volatile var dead = false
        private set

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        val (sock, pin) = TunnelConnector.open(cfg, onRaw)
        s = sock
        inp = WatchedIn(pin) { dead = true }
        out = WatchedOut(sock.getOutputStream()) { dead = true }
    }
    override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)
    override fun getInputStream(): InputStream = inp!!
    override fun getOutputStream(): OutputStream = out!!
    override fun isConnected() = s?.isConnected == true
    override fun isClosed() = s?.isClosed ?: false
    override fun close() { dead = true; runCatching { s?.close() }; super.close() }
    override fun setSoTimeout(timeout: Int) { s?.soTimeout = timeout }
    override fun getSoTimeout() = s?.soTimeout ?: 0
    override fun setTcpNoDelay(on: Boolean) { s?.tcpNoDelay = on }
    override fun setKeepAlive(on: Boolean) { s?.keepAlive = on }
    override fun getInetAddress(): InetAddress? = s?.inetAddress
    override fun getPort() = s?.port ?: 0
}

class TunnelSocketFactory(private val cfg: TunnelConfig) : SocketFactory() {
    private val raws = CopyOnWriteArrayList<Socket>()
    private val socks = CopyOnWriteArrayList<TunnelSocket>()

    override fun createSocket(): Socket = TunnelSocket(cfg) { raws.add(it) }.also { socks.add(it) }
    override fun createSocket(h: String?, p: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(h: String?, p: Int, la: InetAddress?, lp: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(a: InetAddress?, p: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(a: InetAddress?, p: Int, la: InetAddress?, lp: Int): Socket = throw UnsupportedOperationException()

    /** True once the carrier connection has failed or been closed. */
    fun isDead(): Boolean = socks.any { it.dead }

    /** Closes the underlying TCP sockets: aborts a connect/handshake in progress or kills a live link. */
    fun abort() { raws.forEach { runCatching { it.close() } } }
}
