package com.minerunner.mobileai

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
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
            val isMain = thread === Looper.getMainLooper().thread
            writeLog(appContext, thread, isMain, throwable)
            val now = SystemClock.elapsedRealtime()
            if (now - windowStart > 60_000L) {
                windowStart = now
                crashCount = 0
            }
            crashCount++
            if (!isMain && crashCount <= 3) {
                try {
                    recover?.invoke()
                } catch (e: Exception) {
                }
                return@setDefaultUncaughtExceptionHandler
            }
            scheduleRestart(appContext)
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun writeLog(context: Context, thread: Thread, isMain: Boolean, throwable: Throwable) {
        val trace = try {
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            sw.toString()
        } catch (e: Exception) {
            ""
        }
        val entry = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) +
            " thread=" + thread.name + (if (isMain) " [MAIN]" else "") + "\n" +
            throwable.javaClass.name + ": " + throwable.message + "\n" + trace + "\n"
        val targets = mutableListOf<File>(File(context.filesDir, "crash.log"))
        try {
            context.getExternalFilesDir(null)?.let { targets.add(File(it, "crash.log")) }
        } catch (e: Exception) {
        }
        for (f in targets) {
            try {
                f.appendText(entry)
                if (f.length() > 200_000L) {
                    val text = f.readText()
                    f.writeText(text.substring(text.length - 100_000L))
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun scheduleRestart(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pending = PendingIntent.getBroadcast(
                context, 1,
                Intent(context, BootReceiver::class.java).setAction(AssistantService.ACTION_WATCHDOG),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 2_000L, pending
            )
        } catch (e: Exception) {
        }
    }
}
