package com.minerunner.mobileai

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashGuard {
    @Volatile
    private var crashCount = 0

    @Volatile
    private var windowStart = 0L

    @Volatile
    private var installed = false

    fun install(appContext: Context, recover: (() -> Unit)?) {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                File(appContext.filesDir, "crash.log").appendText(
                    SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) +
                        " " + throwable.javaClass.name + ": " + throwable.message + "\n"
                )
            } catch (e: Exception) {
            }
            val now = SystemClock.elapsedRealtime()
            if (now - windowStart > 60_000L) {
                windowStart = now
                crashCount = 0
            }
            crashCount++
            if (crashCount <= 3) {
                try {
                    recover?.invoke()
                } catch (e: Exception) {
                }
                return@setDefaultUncaughtExceptionHandler
            }
            previous?.uncaughtException(thread, throwable)
        }
    }
}
