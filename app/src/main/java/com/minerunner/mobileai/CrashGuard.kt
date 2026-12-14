package com.minerunner.mobileai

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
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

    @Volatile
    private var recover: (() -> Unit)? = null

    fun setRecover(r: (() -> Unit)?) {
        recover = r
    }

    fun install(appContext: Context) {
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

    fun logMarker(context: Context, line: String) {
        val entry = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) + " " + line + "\n"
        for (f in logFiles(context)) {
            try {
                f.appendText(entry)
                capFile(f)
            } catch (e: Exception) {
            }
        }
        mirrorToDownloads(context)
    }

    private fun logFiles(context: Context): List<File> {
        val targets = mutableListOf<File>(File(context.filesDir, "crash.log"))
        try {
            context.getExternalFilesDir(null)?.let { targets.add(File(it, "crash.log")) }
        } catch (e: Exception) {
        }
        return targets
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
        for (f in logFiles(context)) {
            try {
                f.appendText(entry)
                capFile(f)
            } catch (e: Exception) {
            }
        }
        mirrorToDownloads(context)
    }

    private fun capFile(f: File) {
        if (f.length() > 200_000L) {
            val text = f.readText()
            f.writeText(text.substring(text.length - 100_000))
        }
    }

    private fun mirrorToDownloads(context: Context) {
        try {
            val src = File(context.filesDir, "crash.log")
            if (!src.exists()) return
            val text = src.readText().takeLast(60_000)
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                try {
                    resolver.delete(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        MediaStore.Downloads.DISPLAY_NAME + "=?",
                        arrayOf("mobileai-crash.log")
                    )
                } catch (e: Exception) {
                }
                val values = ContentValues()
                values.put(MediaStore.Downloads.DISPLAY_NAME, "mobileai-crash.log")
                values.put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                values.put(MediaStore.Downloads.IS_PENDING, 1)
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(text.toByteArray())
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS
                )
                dir.mkdirs()
                File(dir, "mobileai-crash.log").writeText(text)
            }
        } catch (e: Exception) {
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
