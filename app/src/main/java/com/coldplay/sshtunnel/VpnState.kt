package com.coldplay.sshtunnel

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf

enum class Phase { IDLE, CONNECTING, CONNECTED, RECONNECTING, STOPPING }

/** Single source of truth for the UI. Written by SshVpnService, read by Compose. */
object VpnState {
    val phase = mutableStateOf(Phase.IDLE)
    val status = mutableStateOf("Tap the button to connect")
    val isError = mutableStateOf(false)
    val upBytes = mutableLongStateOf(0L)
    val downBytes = mutableLongStateOf(0L)
    val upSpeed = mutableLongStateOf(0L)
    val downSpeed = mutableLongStateOf(0L)
    val connectedAt = mutableLongStateOf(0L)

    fun set(p: Phase, text: String, error: Boolean = false) {
        phase.value = p; status.value = text; isError.value = error
    }

    fun resetStats() {
        upBytes.longValue = 0; downBytes.longValue = 0
        upSpeed.longValue = 0; downSpeed.longValue = 0
        connectedAt.longValue = 0
    }
}
