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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.content.ClipData
import android.content.ClipboardManager
import java.io.File
import java.io.IOException

class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var toggle: Button
    private lateinit var nameInput: EditText
    private lateinit var saveName: Button
    private lateinit var help: Button
    private lateinit var errorLog: Button
    private lateinit var shareApp: Button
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
        help = findViewById(R.id.help)
        help.setOnClickListener { showHelp() }
        errorLog = findViewById(R.id.errorLog)
        errorLog.setOnClickListener { showErrorLog() }
        shareApp = findViewById(R.id.shareApp)
        shareApp.setOnClickListener { sendAppToFriend() }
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

    private fun sendAppToFriend() {
        shareApp.isEnabled = false
        shareApp.text = "Preparing… جاري التحضير"
        Thread {
            var ok = false
            try {
                val srcPath = applicationInfo.sourceDir
                if (srcPath != null) {
                    val dir = File(cacheDir, "apks")
                    dir.mkdirs()
                    File(dir, "MobileAI.apk").delete()
                    File(srcPath).copyTo(File(dir, "MobileAI.apk"), overwrite = true)
                    val uri = FileProvider.getUriForFile(
                        this, packageName + ".fileprovider", File(dir, "MobileAI.apk")
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/vnd.android.package-archive"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runOnUiThread {
                        startActivity(Intent.createChooser(intent, "Send Mobile AI"))
                    }
                    ok = true
                }
            } catch (e: Exception) {
            }
            runOnUiThread {
                shareApp.isEnabled = true
                shareApp.text = getString(R.string.share_app)
                if (!ok) {
                    status.text = getString(R.string.share_failed)
                }
            }
        }.start()
    }

    private fun showErrorLog() {
        val parts = mutableListOf<String>()
        listOf(
            File(filesDir, "crash.log"),
            getExternalFilesDir(null)?.let { File(it, "crash.log") },
            getExternalFilesDir(null)?.let { File(it, "activity.log") }
        ).filterNotNull().forEach { f ->
            try {
                if (f.exists() && f.length() > 0) {
                    parts.add("===== " + f.name + " =====\n" + f.readText())
                }
            } catch (e: Exception) {
            }
        }
        val text = if (parts.isEmpty()) {
            "No errors recorded — لا أخطاء مسجلة."
        } else {
            parts.joinToString("\n\n")
        }
        AlertDialog.Builder(this)
            .setTitle("Error log — سجل الأخطاء")
            .setMessage(text)
            .setPositiveButton("Copy — انسخ") { _, _ ->
                try {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Mobile AI log", text))
                } catch (e: Exception) {
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showHelp() {
        val text = """
            HOW TO USE — طريقة الاستخدام

            1) Press START and allow everything it asks (microphone, phone, contacts, notifications, battery optimization, display over other apps). After that he runs forever by himself — you never need to open this app again.

            2) Say the wake word: "hey <assistant name>" (default: hey phone). In Arabic mode: "يا موبايل".

            3) After the beep, say your command.

            COMMANDS (English):
            - What time is it? / What's the date?
            - Call mama (he searches your contacts and finds her even if you mispronounce)
            - When the phone rings he tells you — say: answer the call, or: decline it / hang up
            - Send a WhatsApp to mama saying I'm coming (opens the chat with your text ready)
            - Set a timer for 5 minutes / Wake me up at 7 am / Remind me to eat at 2 pm
            - Open WhatsApp / Play music / Pause music / Next song / Previous song
            - Turn on wifi / Turn on bluetooth / Open battery settings / Display settings / Storage settings / Date and time settings
            - Alarm volume up / Ring volume down
            - Turn on the flashlight / Louder / Quieter / Mute
            - What's 25 celsius in fahrenheit? / What's 15% of 80? / 10 km to miles
            - Search who invented the phone (he answers out loud, no screen)
            - Remember that my wifi password is 12345 ... then: What's my wifi password?
            - Learn that pizza time means set a timer for 30 minutes
            - Speak arabic / Speak english
            - Say: let's talk — he stays listening without the wake word until you say: stop talking
            - Say: again — he repeats the last thing he did
            - Brightness up / Brightness to 60%
            - Search who invented the phone — he looks it up silently and answers out loud

            الأوامر (عربي):
            - الساعة كام؟ / النهارده كام؟
            - كلم ماما / ابعت واتساب لماما يقول اني جاي
            - لما ييجي اتصال هيقولك — قول: رد على الاتصال، أو: ارفضه
            - حط تايمر 5 دقايق / صحيني الساعة 7 / فكرني بدوا الدوا الساعة 9
            - افتح واتساب / شغل موسيقي / اقفل الأغنية / اللي بعدها / اللي قبلها
            - شغل الواي فاي / افتح البلوتوث / اعدادات الشاشه / اعدادات التخزين / اعدادات التاريخ
            - صوت المنبه اعلي / صوت الرنين اقل
            - ولع النور / اعلي صوت / قلل الصوت / اسكت الصوت
            - اتعلم ان وقت البيتزا يعني حط تايمر 30 دقيقة
            - انسى وقت البيتزا (لينسي حاجة اتعلملك)
            - اتكلم انجليزي للتحويل للإنجليزي
            - قول: يلا نتكلم — هيفضل سامعك من غير كلمة السحب لحد ما تقول: خلاص كفاية
            - قول: تاني — يعيد آخر حاجة عملها
            - السطوع اعلي / السطوع اقل
            - دور علي مين اخترع التليفون — يدور في الخلفية ويجاكم بصوت عالي

            GOOD TO KNOW:
            - Everything works offline, except questions he answers out loud (those need internet).
            - He cleans the phone in the background and warns you about battery and storage.
            - If he ever stops: open the app once, press START, and he stays alive again.
            - If he crashes: open the app, tap Error log, then Copy, and send it.
            - If the app itself won't open: Files app > Downloads > mobileai-crash.log
            - If his Arabic voice sounds off: Settings > General management > Text-to-speech > Install voice data > Arabic.
        """.trimIndent()
        AlertDialog.Builder(this)
            .setTitle("How to use — طريقة الاستخدام")
            .setMessage(text)
            .setPositiveButton("Got it — تمام", null)
            .show()
    }

    private fun requestPermissions() {
        val wanted = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.READ_PHONE_STATE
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
