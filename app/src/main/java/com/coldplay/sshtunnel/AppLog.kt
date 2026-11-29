package com.coldplay.sshtunnel

import androidx.compose.runtime.mutableStateListOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppLog {
    val lines = mutableStateListOf<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    @Synchronized fun add(msg: String) {
        lines.add("${fmt.format(Date())}  $msg")
        while (lines.size > 500) lines.removeAt(0)
    }
    fun clear() = lines.clear()
}
