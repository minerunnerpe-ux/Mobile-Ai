package com.minerunner.mobileai

import android.app.ActivityManager
import android.content.Context

object DeviceProfile {
    enum class Tier { LOW, MID, HIGH }

    @Volatile
    private var cached: Tier? = null

    fun tier(context: Context): Tier {
        cached?.let { return it }
        val tier = detect(context)
        cached = tier
        return tier
    }

    private fun detect(context: Context): Tier {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val totalMb = info.totalMem / (1024L * 1024L)
            val cores = Runtime.getRuntime().availableProcessors()
            when {
                totalMb <= 2600L || cores <= 4 -> Tier.LOW
                totalMb >= 6000L && cores >= 8 -> Tier.HIGH
                else -> Tier.MID
            }
        } catch (e: Exception) {
            Tier.MID
        }
    }

    fun describe(context: Context): String {
        return when (tier(context)) {
            Tier.LOW -> "LOW — smooth mode for low-end phones"
            Tier.MID -> "MID — balanced mode"
            Tier.HIGH -> "HIGH — full power mode"
        }
    }

    fun healthIntervalMs(context: Context): Long = when (tier(context)) {
        Tier.LOW -> 240_000L
        Tier.MID -> 120_000L
        Tier.HIGH -> 90_000L
    }

    fun optimizeIntervalMs(context: Context): Long = when (tier(context)) {
        Tier.LOW -> 45 * 60_000L
        Tier.MID -> 30 * 60_000L
        Tier.HIGH -> 20 * 60_000L
    }

    fun pressureMb(context: Context): Int = when (tier(context)) {
        Tier.LOW -> 350
        else -> 300
    }

    fun criticalMb(context: Context): Int = when (tier(context)) {
        Tier.LOW -> 200
        else -> 150
    }
}
