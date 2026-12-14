package com.minerunner.mobileai

import android.app.Application

class MobileAiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashGuard.install(this)
        CrashGuard.logMarker(this, "process started")
    }
}
