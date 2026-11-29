package com.coldplay.sshtunnel

import java.util.Locale

fun fmtBytes(n: Long): String {
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = n.toDouble(); var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    return if (i == 0) "$n B" else String.format(Locale.US, "%.1f %s", v, units[i])
}

fun fmtRate(n: Long) = fmtBytes(n) + "/s"

fun fmtDuration(ms: Long): String {
    val s = maxOf(ms, 0L) / 1000
    return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
}

fun fmtDate(ms: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ms))
