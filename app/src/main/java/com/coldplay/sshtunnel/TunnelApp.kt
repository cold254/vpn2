package com.coldplay.sshtunnel

import android.app.Application
import java.io.File

/** Installs the crash recorder at process start, so crashes in the service (no UI running) are captured too. */
class TunnelApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val crashFile = File(filesDir, "crash.txt")
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { crashFile.writeText(android.util.Log.getStackTraceString(e)) }
            old?.uncaughtException(t, e)
        }
    }
}
