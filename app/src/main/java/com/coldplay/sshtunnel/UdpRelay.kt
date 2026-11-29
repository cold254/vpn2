package com.coldplay.sshtunnel

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicLong

/**
 * One SOCKS5 UDP ASSOCIATE session.
 *
 * hev sends SOCKS5-framed datagrams (RSV RSV FRAG ATYP ADDR PORT DATA) to a loopback UDP socket. They are
 * re-framed for badvpn-udpgw, which runs on the SSH server and is reached through a direct-tcpip channel:
 *   frame   = u16 length (little endian) + payload
 *   payload = u8 flags (0x01 keepalive, 0x08 IPv6) + u16 connection id (LE) + addr (4 or 16 bytes) + u16 port (BE) + data
 */
class UdpRelay(
    private val ds: DatagramSocket,
    private val gin: InputStream,
    private val gout: OutputStream,
    private val up: AtomicLong,
    private val down: AtomicLong
) {
    @Volatile private var client: SocketAddress? = null
    private val ids = HashMap<String, Int>()
    private var nextId = 1

    /** Blocks until the SOCKS control connection closes. */
    fun run(control: InputStream) {
        Thread({ downlink() }, "udp-down").apply { isDaemon = true; start() }
        Thread({
            try { while (control.read() >= 0) { /* wait for the control connection to close */ } } catch (_: Exception) {}
            runCatching { ds.close() }
        }, "udp-ctl").apply { isDaemon = true; start() }
        uplink()
        runCatching { ds.close() }
    }

    private fun uplink() {
        val buf = ByteArray(4096)
        val pkt = DatagramPacket(buf, buf.size)
        try {
            while (true) {
                pkt.setLength(buf.size)
                ds.receive(pkt)
                val from = pkt.socketAddress
                if (client == null) client = from else if (client != from) continue   // only the first sender is served
                val len = pkt.length
                if (len < 10 || buf[2].toInt() != 0) continue                          // too short, or fragmented
                val atyp = buf[3].toInt()
                val alen = when (atyp) { 1 -> 4; 4 -> 16; else -> continue }           // hev sends IPs, never names
                var off = 4
                if (len < off + alen + 2) continue
                val addr = buf.copyOfRange(off, off + alen); off += alen
                val port = ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF); off += 2
                val dataLen = len - off

                val key = "$atyp:${addr.joinToString(".") { (it.toInt() and 0xFF).toString() }}:$port"
                if (ids.size > 60000) { ids.clear(); nextId = 1 }
                val id = ids.getOrPut(key) { nextId++ }

                val plen = 3 + alen + 2 + dataLen
                val out = ByteArray(2 + plen)
                out[0] = (plen and 0xFF).toByte(); out[1] = ((plen shr 8) and 0xFF).toByte()
                out[2] = (if (atyp == 4) 8 else 0).toByte()
                out[3] = (id and 0xFF).toByte(); out[4] = ((id shr 8) and 0xFF).toByte()
                System.arraycopy(addr, 0, out, 5, alen)
                out[5 + alen] = (port shr 8).toByte(); out[6 + alen] = port.toByte()
                System.arraycopy(buf, off, out, 7 + alen, dataLen)
                synchronized(gout) { gout.write(out); gout.flush() }
                up.addAndGet(dataLen.toLong())
            }
        } catch (_: Exception) {}
    }

    private fun downlink() {
        val din = DataInputStream(gin)
        try {
            while (true) {
                val plen = din.readUnsignedByte() or (din.readUnsignedByte() shl 8)
                val p = ByteArray(plen); din.readFully(p)
                if (plen < 3) continue
                val flags = p[0].toInt() and 0xFF
                if ((flags and 1) != 0) continue                                       // keepalive
                val v6 = (flags and 8) != 0
                val alen = if (v6) 16 else 4
                val dataOff = 3 + alen + 2
                if (plen < dataOff) continue
                val dataLen = plen - dataOff
                val out = ByteArray(4 + alen + 2 + dataLen)                            // RSV RSV FRAG already 0
                out[3] = (if (v6) 4 else 1).toByte()
                System.arraycopy(p, 3, out, 4, alen + 2)                               // source addr + port
                System.arraycopy(p, dataOff, out, 4 + alen + 2, dataLen)
                val to = client ?: continue
                ds.send(DatagramPacket(out, out.size, to))
                down.addAndGet(dataLen.toLong())
            }
        } catch (_: Exception) {}
        runCatching { ds.close() }
    }
}
