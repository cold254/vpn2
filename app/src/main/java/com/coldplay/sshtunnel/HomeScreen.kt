@file:OptIn(ExperimentalMaterial3Api::class)
package com.coldplay.sshtunnel

import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(openServer: () -> Unit, openTunnel: () -> Unit) {
    val ctx = LocalContext.current
    val phase by VpnState.phase
    val status by VpnState.status
    val isError by VpnState.isError

    fun begin() {
        VpnState.set(Phase.CONNECTING, "Starting…")
        SshVpnService.start(ctx)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) begin()
        else VpnState.set(Phase.IDLE, "VPN permission was not granted", error = true)
    }

    fun toggle() {
        when (phase) {
            Phase.IDLE -> {
                Store.expiredMessage()?.let { VpnState.set(Phase.IDLE, it, error = true); return }
                if (Store.p["host"].orEmpty().isBlank() || Store.p["user"].orEmpty().isBlank()) {
                    VpnState.set(Phase.IDLE, "Enter the server host and username first", error = true)
                    openServer(); return
                }
                Store.save(ctx)
                val intent = VpnService.prepare(ctx)
                if (intent == null) begin() else permission.launch(intent)
            }
            Phase.STOPPING -> {}
            else -> SshVpnService.stop(ctx)
        }
    }

    val title = when (phase) {
        Phase.IDLE -> "Disconnected"
        Phase.CONNECTING -> "Connecting"
        Phase.CONNECTED -> "Connected"
        Phase.RECONNECTING -> "Reconnecting"
        Phase.STOPPING -> "Disconnecting"
    }
    val titleColor = when (phase) {
        Phase.CONNECTED -> Ui.Ok
        Phase.CONNECTING, Phase.RECONNECTING -> Ui.Warn
        else -> MaterialTheme.colorScheme.onBackground
    }
    val host = Store.p["host"].orEmpty()
    val locked = Store.isLocked()
    val serverSummary = when {
        locked -> Store.p["profileName"].orEmpty().ifBlank { "Locked configuration" }
        host.isBlank() -> "Not set up yet"
        else -> "${Store.p["user"].orEmpty()}@$host:${Store.p["port"].orEmpty()}"
    }
    val tunnelSummary = if (locked) "Hidden by the owner"
        else Store.from().label + if (Store.p["custom"] == "true" && Store.from().usesPayload) " with custom payload" else ""

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(20.dp))
        Text(
            "SSH Tunnel", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Start)
        )
        Spacer(Modifier.height(16.dp))
        Dial(phase) { toggle() }
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = titleColor)
        Spacer(Modifier.height(4.dp))
        Text(
            status, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = if (isError) Ui.Bad else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Spacer(Modifier.height(24.dp))
        Stats(phase)
        Spacer(Modifier.height(12.dp))
        Panel(Modifier.fillMaxWidth()) {
            ConfigRow("Server", serverSummary, openServer)
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            ConfigRow("Tunnel", tunnelSummary, openTunnel)
        }
        Store.expiresAt().takeIf { it > 0 }?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                "Expires ${fmtDate(it)}", style = MaterialTheme.typography.bodySmall,
                color = if (Store.expiredMessage() != null) Ui.Bad else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ConfigRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(72.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1)
        Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The one expressive element: a ring of ticks that sweeps while working and locks solid once connected. */
@Composable
private fun Dial(phase: Phase, onClick: () -> Unit) {
    val busy = phase == Phase.CONNECTING || phase == Phase.RECONNECTING
    val target = when (phase) {
        Phase.CONNECTED -> Ui.Ok
        Phase.CONNECTING, Phase.RECONNECTING -> Ui.Warn
        Phase.STOPPING -> Ui.Idle
        Phase.IDLE -> MaterialTheme.colorScheme.primary
    }
    val color by animateColorAsState(target, label = "dial-colour")
    val sweep by rememberInfiniteTransition(label = "dial").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "sweep"
    )
    val disc = MaterialTheme.colorScheme.surfaceVariant
    Box(
        Modifier.size(264.dp).clip(CircleShape).clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null,
            enabled = phase != Phase.STOPPING, onClick = onClick
        ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val outer = size.minDimension / 2
            if (phase == Phase.CONNECTED) {
                drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.20f), Color.Transparent), center = center, radius = outer), radius = outer)
            }
            val ticks = 60
            for (i in 0 until ticks) {
                val f = i / ticks.toFloat()
                val alpha = when {
                    phase == Phase.CONNECTED -> 1f
                    busy -> { val d = (((sweep - f) % 1f) + 1f) % 1f; 0.16f + 0.84f * (1f - d) * (1f - d) }
                    else -> 0.28f
                }
                val a = Math.toRadians(f * 360.0 - 90.0)
                val dx = cos(a).toFloat(); val dy = sin(a).toFloat()
                val long = i % 5 == 0
                val r1 = outer * (if (long) 0.80f else 0.86f)
                drawLine(
                    color.copy(alpha = alpha),
                    center + Offset(dx * r1, dy * r1), center + Offset(dx * outer * 0.98f, dy * outer * 0.98f),
                    strokeWidth = (if (long) 3.dp else 2.dp).toPx(), cap = StrokeCap.Round
                )
            }
            drawCircle(disc, radius = outer * 0.62f)
            drawCircle(color.copy(alpha = 0.55f), radius = outer * 0.62f, style = Stroke(1.5.dp.toPx()))
        }
        PowerGlyph(color, Modifier.size(56.dp))
    }
}

@Composable
private fun Stats(phase: Phase) {
    val since = VpnState.connectedAt.longValue
    val now by produceState(System.currentTimeMillis(), since) {
        while (true) { value = System.currentTimeMillis(); delay(1000) }
    }
    val live = since > 0 && (phase == Phase.CONNECTED || phase == Phase.RECONNECTING)
    Panel(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Stat("Download", fmtRate(VpnState.downSpeed.longValue), "Total " + fmtBytes(VpnState.downBytes.longValue), Modifier.weight(1f))
            VDivider()
            Stat("Upload", fmtRate(VpnState.upSpeed.longValue), "Total " + fmtBytes(VpnState.upBytes.longValue), Modifier.weight(1f))
            VDivider()
            Stat("Time", if (live) fmtDuration(now - since) else "00:00:00", "this session", Modifier.weight(1f))
        }
    }
}

@Composable
private fun VDivider() {
    Box(Modifier.width(1.dp).height(48.dp).background(MaterialTheme.colorScheme.outline))
}

@Composable
private fun Stat(label: String, value: String, sub: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}
