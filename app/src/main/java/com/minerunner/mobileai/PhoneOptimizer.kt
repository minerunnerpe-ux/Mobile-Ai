package com.minerunner.mobileai

import android.app.ActivityManager
import android.content.Context
import android.content.Intent

object PhoneOptimizer {

    private val keep = listOf(
        "com.android", "com.google", "com.samsung", "com.sec",
        "com.qualcomm", "org.codeaurora", "android", "com.miui",
        "com.oppo", "com.coloros", "com.realme", "com.oneplus",
        "com.vivo", "com.transsion", "com.heytap"
    )

    private val protect = listOf(
        "launcher", "music", "audio", "spotify", "youtube", "soundcloud",
        "podcast", "player", "media", "dialer", "messaging", "keyboard",
        "wallet", "bank", "health", "clock"
    )

    @Volatile
    private var lastRun = 0L

    fun optimize(context: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRun < 5 * 60_000L) return
        lastRun = now
        Thread {
            try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val pm = context.packageManager
                val self = context.packageName
                val launchables = pm.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
                )
                val seen = HashSet<String>()
                for (info in launchables) {
                    val pkg = info.activityInfo.packageName ?: continue
                    if (pkg == self || !seen.add(pkg)) continue
                    if (keep.any { pkg.startsWith(it) }) continue
                    if (protect.any { pkg.contains(it) }) continue
                    try {
                        am.killBackgroundProcesses(pkg)
                    } catch (e: Exception) {
                    }
                }
            } catch (e: Exception) {
            }
        }.start()
    }
}
