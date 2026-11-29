package com.coldplay.sshtunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import hev.htproxy.TProxyService
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.password.PasswordUtils
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.net.InetAddress
import java.security.Security
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Foreground VPN service.
 *
 * Lifecycle: one worker thread owns the whole session. The TUN interface and hev stay up for the entire
 * session; only the SSH link is rebuilt when it drops, so traffic never leaks outside the tunnel while
 * reconnecting. Stop requests close the carrier socket, which aborts any connect in progress.
 */
class SshVpnService : VpnService() {
    @Volatile private var stopping = false
    private var worker: Thread? = null
    private var tun: ParcelFileDescriptor? = null
    private var socks: SocksServer? = null
    private var hevStarted = false
    private var cbRegistered = false
    @Volatile private var ssh: SSHClient? = null
    @Volatile private var factory: TunnelSocketFactory? = null
    @Volatile private var verifier: PinningVerifier? = null
    @Volatile private var cfgRef: TunnelConfig? = null
    @Volatile private var boundNetwork: Network? = null
    private val wake = Semaphore(0)
    private lateinit var cm: ConnectivityManager

    private val netCb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { wake.release() }
        override fun onLost(network: Network) {
            // The network our SSH link runs on is gone: drop it now instead of waiting for keepalive to time out.
            if (network == boundNetwork && VpnState.phase.value == Phase.CONNECTED) {
                AppLog.add("Network lost, reconnecting")
                factory?.abort()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        cm = getSystemService(ConnectivityManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "VPN status", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { requestStop(); return START_NOT_STICKY }
        // Must happen right away: Android kills a service started with startForegroundService() that doesn't do this.
        runCatching { goForeground(notification("Connecting…")) }.onFailure { AppLog.add("Foreground start failed: ${it.message}") }
        if (worker?.isAlive == true) return START_STICKY
        // A null intent means Android restarted us (process death or always-on VPN): reconnect with the saved profile.
        stopping = false
        Store.ensureLoaded(this)
        worker = Thread({ runVpn() }, "ssh-vpn").also { it.start() }
        return START_STICKY
    }

    private fun goForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }

    private fun notification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SshVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle("SSH Tunnel")
            .setContentText(text)
            .setContentIntent(openApp)
            .addAction(0, "Disconnect", stop)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification(text: String) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text)) }
    }

    private fun requestStop() {
        stopping = true
        if (VpnState.phase.value != Phase.IDLE) VpnState.set(Phase.STOPPING, "Disconnecting…")
        factory?.abort()
        wake.release()
        if (worker?.isAlive != true) { teardown(); finish() }   // nothing running: clean up here
    }

    // ---------------------------------------------------------------- session

    private fun runVpn() {
        var everConnected = false
        var attempt = 0
        var endMessage: String? = null
        var failure: Throwable? = null
        try {
            val cfg = Store.config()
            cfgRef = cfg
            Store.expiredMessage()?.let { throw ConfigExpiredException(it) }
            // A locked configuration never shows the server name in the UI, notification or log.
            val label = if (cfg.locked) "the server" else cfg.host
            VpnState.resetStats()
            VpnState.set(Phase.CONNECTING, "Connecting to $label…")
            Security.removeProvider("BC"); Security.insertProviderAt(BouncyCastleProvider(), 1)
            registerNetworkCallback()
            while (!stopping) {
                if (everConnected && cm.activeNetwork == null) {
                    VpnState.set(Phase.RECONNECTING, "Waiting for network…")
                    wake.tryAcquire(5, TimeUnit.SECONDS)
                    continue
                }
                wake.drainPermits()
                try {
                    val c = connectSsh(cfg)
                    ssh = c
                    if (socks == null) startTun(cfg)            // first connect: bring the interface up
                    socks?.ssh = c
                    if (!everConnected) VpnState.connectedAt.longValue = System.currentTimeMillis()
                    everConnected = true; attempt = 0
                    boundNetwork = cm.activeNetwork
                    VpnState.set(Phase.CONNECTED, "Connected to $label")
                    updateNotification("Connected to $label")
                    monitor(c)
                    dropSsh()
                    if (stopping) break
                    AppLog.add("Connection lost")
                } catch (t: Throwable) {
                    if (stopping) break
                    val fatal = t is UserAuthException || t is ConfigExpiredException || verifier?.mismatch == true
                    AppLog.add("Error: " + cfg.redact(t.message ?: t.javaClass.simpleName))
                    // First attempt, wrong credentials, a changed host key, or reconnect turned off: give up and say why.
                    if (fatal || !everConnected || !cfg.autoReconnect) throw t
                    dropSsh()
                }
                if (!cfg.autoReconnect) { endMessage = "Connection lost"; break }
                attempt++
                VpnState.set(Phase.RECONNECTING, "Reconnecting (attempt $attempt)…")
                updateNotification("Reconnecting (attempt $attempt)…")
                wake.tryAcquire(BACKOFF[minOf(attempt - 1, BACKOFF.size - 1)].toLong(), TimeUnit.SECONDS)
            }
        } catch (t: Throwable) {
            failure = t
        } finally {
            teardown()
            VpnState.resetStats()
            val f = failure
            if (f != null && !stopping) {
                AppLog.add("Stopped: ${friendly(f)}")
                VpnState.set(Phase.IDLE, friendly(f), error = true)
            } else {
                VpnState.set(Phase.IDLE, endMessage ?: "Disconnected", error = endMessage != null)
            }
            finish()
        }
    }

    private fun friendly(t: Throwable): String = when {
        verifier?.mismatch == true ->
            "The server's host key changed, so the connection was blocked. If you reinstalled the server, forget the pinned key in SSH server settings."
        t is UserAuthException -> "Login failed. Check the username and password or key."
        else -> (t.message ?: t.javaClass.simpleName).let { m -> cfgRef?.redact(m) ?: m }
    }

    private fun connectSsh(cfg: TunnelConfig): SSHClient {
        val f = TunnelSocketFactory(cfg); factory = f
        if (stopping) throw IllegalStateException("Cancelled")
        val v = PinningVerifier(applicationContext, cfg.locked); verifier = v
        // KEEP_ALIVE expects a reply, so a dead link is detected. The default HEARTBEAT only sends and never notices.
        val config = DefaultConfig().also { it.setKeepAliveProvider(KeepAliveProvider.KEEP_ALIVE) }
        val c = SSHClient(config)
        try {
            c.addHostKeyVerifier(v)
            c.setSocketFactory(f)
            // Pre-built address: no DNS lookup of the SSH host; TunnelConnector does the real connecting.
            c.connect(InetAddress.getByAddress(cfg.host, ByteArray(4)), cfg.port)
            if (VpnState.phase.value == Phase.CONNECTING) VpnState.status.value = "Signing in…"
            if (cfg.key.isNotBlank()) {
                val finder = if (cfg.pass.isBlank()) null else PasswordUtils.createOneOff(cfg.pass.toCharArray())
                c.authPublickey(cfg.user, c.loadKeys(cfg.key, null, finder))
            } else {
                c.authPassword(cfg.user, cfg.pass)
            }
            c.connection.keepAlive.keepAliveInterval = 15
            AppLog.add("SSH authenticated")
            return c
        } catch (t: Throwable) {
            runCatching { f.abort() }; runCatching { c.disconnect() }
            throw t
        }
    }

    /** Blocks while the link is healthy; publishes traffic stats once a second. */
    private fun monitor(c: SSHClient) {
        var last = System.nanoTime()
        var lastUp = socks?.up?.get() ?: 0L
        var lastDown = socks?.down?.get() ?: 0L
        var tick = 0
        while (!stopping && c.isConnected && factory?.isDead() != true) {
            wake.tryAcquire(1, TimeUnit.SECONDS)
            Store.expiredMessage()?.let { throw ConfigExpiredException(it) }
            val now = System.nanoTime()
            val dt = (now - last) / 1e9
            if (dt < 0.9) continue                 // woken early by a network callback
            last = now
            val u = socks?.up?.get() ?: 0L
            val d = socks?.down?.get() ?: 0L
            VpnState.upBytes.longValue = u; VpnState.downBytes.longValue = d
            VpnState.upSpeed.longValue = ((u - lastUp) / dt).toLong()
            VpnState.downSpeed.longValue = ((d - lastDown) / dt).toLong()
            lastUp = u; lastDown = d
            if (++tick % 2 == 0) {
                updateNotification("↓ ${fmtRate(VpnState.downSpeed.longValue)}   ↑ ${fmtRate(VpnState.upSpeed.longValue)}")
            }
        }
        VpnState.upSpeed.longValue = 0; VpnState.downSpeed.longValue = 0
    }

    private fun dropSsh() {
        socks?.ssh = null
        val c = ssh; ssh = null
        factory?.abort()
        runCatching { c?.disconnect() }
    }

    // ---------------------------------------------------------------- tunnel

    private fun startTun(cfg: TunnelConfig) {
        // Random per-session credentials: only hev (inside this process) can use the local SOCKS port.
        val user = UUID.randomUUID().toString().replace("-", "")
        val pass = UUID.randomUUID().toString().replace("-", "")
        val s = SocksServer(cfg.localPort, user, pass, cfg.socksOpen, if (cfg.udp) cfg.udpPort else 0)
        s.start(); socks = s

        val b = Builder().setSession("SSH Tunnel").setMtu(1500)
            .addAddress("10.10.14.1", 32).addRoute("0.0.0.0", 0)
            .addAddress("fd00:10:14::1", 128).addRoute("::", 0)   // route IPv6 too, otherwise it bypasses the tunnel
            .addDnsServer("198.18.0.2")                            // handled by hev mapdns, resolved remotely via SSH
            .addDisallowedApplication(packageName)                 // our own SSH socket bypasses the VPN
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        val t = b.establish() ?: throw IllegalStateException("VPN permission was denied or revoked")
        tun = t; AppLog.add("VPN interface established")

        val yml = File(filesDir, "tproxy.yml")
        yml.writeText(
            """
            tunnel:
              mtu: 1500
              ipv4: 10.10.14.1
              ipv6: 'fd00:10:14::1'
            socks5:
              port: ${s.port}
              address: 127.0.0.1
              udp: '${if (cfg.udp) "udp" else "tcp"}'
              username: '$user'
              password: '$pass'
            mapdns:
              address: 198.18.0.2
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000
            misc:
              log-level: warn
            """.trimIndent()
        )
        // Pass the interface's own descriptor (not a dup): a leaked copy keeps the VPN alive after we close it.
        if (!TProxyService.TProxyStartService(yml.absolutePath, t.fd)) {
            throw IllegalStateException("tun2socks failed to start. Check the config and logs.")
        }
        hevStarted = true
    }

    @Synchronized private fun teardown() {
        if (hevStarted) {
            hevStarted = false
            // Stop hev on a helper thread: if it ever hangs, the VPN interface still gets closed below.
            val stopper = Thread({ runCatching { TProxyService.TProxyStopService() } }, "hev-stop").also { it.start() }
            runCatching { stopper.join(3000) }
            if (stopper.isAlive) AppLog.add("tun2socks was slow to stop; closing the VPN interface anyway")
        }
        runCatching { tun?.close() }; tun = null
        runCatching { socks?.stop() }; socks = null
        dropSsh()
        if (cbRegistered) { runCatching { cm.unregisterNetworkCallback(netCb) }; cbRegistered = false }
        runCatching { File(filesDir, "tproxy.yml").delete() }   // holds this session's SOCKS credentials
    }

    private fun finish() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun registerNetworkCallback() {
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching { cm.registerNetworkCallback(req, netCb); cbRegistered = true }
    }

    override fun onRevoke() = requestStop()
    override fun onDestroy() { requestStop(); super.onDestroy() }

    companion object {
        const val ACTION_START = "com.coldplay.sshtunnel.START"
        const val ACTION_STOP = "com.coldplay.sshtunnel.STOP"
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1
        private val BACKOFF = intArrayOf(2, 4, 8, 15, 30)

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, SshVpnService::class.java).setAction(ACTION_START))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, SshVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}
