package com.minerunner.mobileai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, AssistantService.ACTION_WATCHDOG -> {
                if (!AssistantService.isRunning) {
                    try {
                        context.startForegroundService(Intent(context, AssistantService::class.java))
                    } catch (e: Exception) {
                    }
                }
            }
        }
    }
}
