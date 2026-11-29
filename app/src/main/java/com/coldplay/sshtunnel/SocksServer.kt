package com.coldplay.sshtunnel

import net.schmizz.sshj.SSHClient
import java.io.Closeable
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Local SOCKS5 server. CONNECT becomes an SSH direct-tcpip channel; UDP ASSOCIATE (optional) is relayed
 * through badvpn-udpgw running on the SSH server.
 *
 * The SSH session can be swapped at any time via [ssh], so the VPN interface and hev stay up while the
 * service reconnects.
 */
class SocksServer(
    localPort: Int,
    private val user: String,
    private val pass: String,
    private val allowNoAuth: Boolean,
    private val udpgwPort: Int
) {
    @Volatile var ssh: SSHClient? = null
    val up = AtomicLong()
    val down = AtomicLong()

    private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")
    private val server: ServerSocket = bind(localPort)
    private val live = ConcurrentHashMap.newKeySet<Closeable>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "socks").apply { isDaemon = true } }
    val port: Int get() = server.localPort

    private fun bind(p: Int): ServerSocket {
        fun listen(port: Int) = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(loopback, port), 128)
        }
        return try { listen(p) } catch (e: BindException) {
            AppLog.add("Local port $p is busy, using a random port instead"); listen(0)
        }
    }

    fun start() {
        pool.execute {
            while (true) {
                val c = try { server.accept() } catch (e: Exception) { break }
                try { pool.execute { handle(c) } } catch (e: Exception) { runCatching { c.close() }; break }
            }
        }
    }

    fun stop() {
        runCatching { server.close() }
        live.forEach { runCatching { it.close() } }
        pool.shutdownNow()
    }

    private fun reply(o: OutputStream, code: Int) {
        o.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
    }

    /** SOCKS5 method negotiation. Normally requires the per-session credentials that only hev knows. */
    private fun negotiate(i: DataInputStream, o: OutputStream): Boolean {
        if (i.readUnsignedByte() != 5) return false
        val methods = ByteArray(i.readUnsignedByte()).also { i.readFully(it) }.map { it.toInt() and 0xFF }.toSet()
        if (allowNoAuth && 0 in methods) { o.write(byteArrayOf(5, 0)); o.flush(); return true }
        if (2 in methods) {
            o.write(byteArrayOf(5, 2)); o.flush()
            i.readUnsignedByte()
            val u = ByteArray(i.readUnsignedByte()).also { i.readFully(it) }
            val p = ByteArray(i.readUnsignedByte()).also { i.readFully(it) }
            val ok = MessageDigest.isEqual(u, user.toByteArray()) && MessageDigest.isEqual(p, pass.toByteArray())
            o.write(byteArrayOf(1, if (ok) 0 else 1)); o.flush()
            return ok
        }
        o.write(byteArrayOf(5, 0xFF.toByte())); o.flush()
        return false
    }

    private fun handle(c: Socket) {
        live.add(c)
        try {
            c.tcpNoDelay = true
            c.soTimeout = 15000      // handshake only; cleared before data flows
            val i = DataInputStream(c.getInputStream()); val o = c.getOutputStream()
            if (!negotiate(i, o)) return
            i.readUnsignedByte()
            val cmd = i.readUnsignedByte(); i.readUnsignedByte()
            val host = when (i.readUnsignedByte()) {
                1 -> ByteArray(4).also { i.readFully(it) }.let { InetAddress.getByAddress(it).hostAddress }
                3 -> String(ByteArray(i.readUnsignedByte()).also { i.readFully(it) })
                4 -> ByteArray(16).also { i.readFully(it) }.let { InetAddress.getByAddress(it).hostAddress }
                else -> { reply(o, 8); return }
            }
            val port = i.readUnsignedShort()
            c.soTimeout = 0
            when (cmd) {
                1 -> connect(c, i, o, host ?: "", port)
                3 -> if (udpgwPort > 0) associate(i, o) else reply(o, 7)
                else -> reply(o, 7)
            }
        } catch (_: Exception) {
        } finally {
            live.remove(c); runCatching { c.close() }
        }
    }

    private fun connect(c: Socket, i: InputStream, o: OutputStream, host: String, port: Int) {
        val s = ssh
        if (s == null) { reply(o, 3); return }
        val ch = try { s.newDirectConnection(host, port) } catch (e: Exception) { reply(o, 5); return }
        reply(o, 0)
        val first = CountDownLatch(1)
        val both = CountDownLatch(2)
        val chOut = ch.outputStream
        val chIn = ch.inputStream
        try {
            pool.execute {
                try { pump(i, chOut, up) { runCatching { chOut.close() } } } finally { first.countDown(); both.countDown() }
            }
            pool.execute {
                try { pump(chIn, o, down) { runCatching { c.shutdownOutput() } } } finally { first.countDown(); both.countDown() }
            }
            first.await()
            // One side finished (half-close). Give the other side time to drain, then force-close.
            both.await(120, TimeUnit.SECONDS)
        } finally {
            runCatching { ch.close() }
        }
    }

    private fun pump(a: InputStream, b: OutputStream, counter: AtomicLong, onEof: () -> Unit) {
        val buf = ByteArray(32768)
        try {
            while (true) {
                val n = a.read(buf); if (n < 0) break
                b.write(buf, 0, n); b.flush()
                counter.addAndGet(n.toLong())
            }
        } catch (_: Exception) {}
        onEof()
    }

    /** SOCKS5 UDP ASSOCIATE: datagrams from hev go to the server's badvpn-udpgw over an SSH channel. */
    private fun associate(control: InputStream, o: OutputStream) {
        val s = ssh
        if (s == null) { reply(o, 3); return }
        val ch = try { s.newDirectConnection("127.0.0.1", udpgwPort) } catch (e: Exception) {
            AppLog.add("udpgw is not reachable on the server (127.0.0.1:$udpgwPort)"); reply(o, 5); return
        }
        val ds = DatagramSocket(0, loopback)
        live.add(ds)
        try {
            val p = ds.localPort
            o.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, (p shr 8).toByte(), p.toByte())); o.flush()
            UdpRelay(ds, ch.inputStream, ch.outputStream, up, down).run(control)
        } finally {
            live.remove(ds); runCatching { ds.close() }; runCatching { ch.close() }
        }
    }
}
