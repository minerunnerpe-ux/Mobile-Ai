package com.minerunner.mobileai

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.IOException

class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var toggle: Button
    private lateinit var nameInput: EditText
    private lateinit var saveName: Button
    private var running = false

    private val logReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val line = intent?.getStringExtra(EXTRA_LOG) ?: return
            log.append("$line\n")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)
        log = findViewById(R.id.log)
        toggle = findViewById(R.id.toggle)
        toggle.isEnabled = false
        toggle.setOnClickListener {
            if (running) stopAssistant() else startAssistant()
        }
        nameInput = findViewById(R.id.nameInput)
        saveName = findViewById(R.id.saveName)
        nameInput.setText(prefs().getString(MainActivity.KEY_NAME, ""))
        saveName.setOnClickListener {
            val name = nameInput.text.toString().trim()
                .ifBlank { getString(R.string.default_name) }
            prefs().edit().putString(MainActivity.KEY_NAME, name).apply()
            status.text = getString(R.string.name_saved, name)
            if (running) {
                stopAssistant()
                startAssistant()
            }
        }
        requestPermissions()
    }

    private fun prefs() = getSharedPreferences("settings", MODE_PRIVATE)

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(ACTION_LOG)
        ContextCompat.registerReceiver(
            this, logReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(logReceiver)
    }

    private fun requestPermissions() {
        val wanted = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.SEND_SMS
        )
        if (Build.VERSION.SDK_INT >= 33) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
        } else {
            unpackModel()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            unpackModel()
        } else {
            status.text = getString(R.string.need_permissions)
        }
    }

    private fun unpackModel() {
        if (ModelHolder.model != null) {
            onModelReady()
            return
        }
        status.text = getString(R.string.unpacking)
        val lang = getSharedPreferences("settings", MODE_PRIVATE)
            .getString("lang", "en") ?: "en"
        ModelHolder.unpack(
            this, lang,
            { _ -> onModelReady() },
            { msg ->
                if (msg == "still-preparing") {
                    status.text = getString(R.string.still_preparing)
                } else {
                    status.text = getString(R.string.model_error, msg)
                    log.append("Model error: $msg\n")
                }
            })
    }

    private fun onModelReady() {
        toggle.isEnabled = true
        status.text = getString(R.string.ready)
        requestRunForever()
    }

    private fun requestRunForever() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        } catch (e: Exception) {
            status.text = getString(R.string.ready)
        }
    }

    private fun startAssistant() {
        ContextCompat.startForegroundService(this, Intent(this, AssistantService::class.java))
        running = true
        toggle.text = getString(R.string.stop)
        status.text = getString(R.string.listening_wake)
    }

    private fun stopAssistant() {
        stopService(Intent(this, AssistantService::class.java))
        running = false
        toggle.text = getString(R.string.start)
        status.text = getString(R.string.stopped)
    }

    companion object {
        const val ACTION_LOG = "com.minerunner.mobileai.LOG"
        const val EXTRA_LOG = "text"
        const val KEY_NAME = "name"
    }
}
