package com.minerunner.mobileai

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.app.ActivityManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.core.content.ContextCompat
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager

class AssistantService : Service(), RecognitionListener {

    private enum class Mode { LOADING, WAKE, ACTIVE }

    private var mode = Mode.LOADING
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speech: SpeechService? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speaking = false
    private var brain: Brain? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastActivity = 0L
    private var lastWakeTrigger = 0L
    private var lastHandled = ""
    private var lastHandledAt = 0L
    private var callWatcherRegistered = false
    private var announcedRinging = false
    private var callCallback: TelephonyCallback? = null
    private var callListener: PhoneStateListener? = null
    private var foregroundStarted = false
    private var fgRetries = 0
    private var ttsLang = ""
    private var arabicHintShown = false
    private var warnedStorage = false
    private var warnedBatteryAt = -1
    private var warnedMemory = false
    @Volatile private var restartingRecognizer = false
    private var recognizerRetries = 0
    private var tone: ToneGenerator? = null
    private lateinit var notifications: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        CrashGuard.setRecover {
            handler.post {
                try {
                    speech?.stop()
                    speech?.shutdown()
                    speech = null
                    recognizer?.close()
                    recognizer = null
                    if (mode != Mode.LOADING) startWakeMode()
                    if (tts == null) initTts()
                } catch (e: Exception) {
                    Log.w(TAG, "Recovery failed", e)
                }
            }
        }
        notifications = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_STATUS, "Assistant status", NotificationManager.IMPORTANCE_LOW)
        )
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Timers and reminders", NotificationManager.IMPORTANCE_DEFAULT)
        )
        startAsForeground("Starting...")
        log("Device profile: " + DeviceProfile.describe(this))
        initTts()
        brain = Brain(this, handler) { say(it) }
        brain?.onLanguageSwitch = { switchLanguage(it) }
        scheduleWatchdog()
        loadActiveModel()
        registerCallWatcher()
        handler.postDelayed(idleCheck, 1000)
        handler.postDelayed(healthCheck, DeviceProfile.healthIntervalMs(this))
    }

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.let { engine ->
                    ttsLang = ""
                    configureLanguage(engine, prefsLang())
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        speaking = true
                    }

                    override fun onDone(utteranceId: String?) {
                        speaking = false
                        handler.post { resumeListening() }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        speaking = false
                        handler.post { resumeListening() }
                    }
                    })
                }
            } else {
                tts?.shutdown()
                tts = null
            }
        }
    }

    private fun prefsLang(): String {
        return getSharedPreferences("settings", MODE_PRIVATE)
            .getString("lang", "en") ?: "en"
    }

    private fun configureLanguage(engine: TextToSpeech, lang: String) {
        if (lang == "ar") {
            try {
                val arabic = engine.voices
                    ?.filter { it.locale.language == "ar" && !it.isNetworkConnectionRequired }
                val best = arabic?.maxByOrNull { it.quality }
                if (best != null) {
                    engine.voice = best
                    engine.language = best.locale
                } else {
                    val status = engine.setLanguage(Locale("ar", "EG"))
                    if ((status == TextToSpeech.LANG_MISSING_DATA ||
                            status == TextToSpeech.LANG_NOT_SUPPORTED) && !arabicHintShown
                    ) {
                        arabicHintShown = true
                        say("To hear Arabic replies, install an Arabic voice in your phone's text-to-speech settings.")
                    }
                }
                engine.setSpeechRate(0.95f)
                engine.setPitch(1.0f)
            } catch (e: Exception) {
                Log.w(TAG, "Arabic voice config failed", e)
            }
        } else {
            configureVoice(engine)
        }
    }

    private fun switchLanguage(lang: String) {
        if (lang == prefsLang()) return
        getSharedPreferences("settings", MODE_PRIVATE)
            .edit().putString("lang", lang).apply()
        handler.post {
            speech?.stop()
            speech?.shutdown()
            speech = null
            recognizer?.close()
            recognizer = null
            mode = Mode.LOADING
            updateNotification(
                if (lang == "ar") "جاري تحميل الأذن العربية..." else "Switching to English..."
            )
            handler.postDelayed({
                try {
                    ModelHolder.closeActive()
                    loadActiveModel()
                } catch (e: Exception) {
                    Log.w(TAG, "Language switch failed", e)
                    loadActiveModel()
                }
            }, 500)
        }
    }

    private fun loadActiveModel() {
        mode = Mode.LOADING
        ModelHolder.unpack(
            this, prefsLang(),
            { m: Model -> initModel(m) },
            { msg: String ->
                Log.e(TAG, "Model unpack failed: $msg")
                updateNotification("Voice error — retrying automatically")
                stopSelf()
            })
    }

    private val healthCheck = object : Runnable {
        override fun run() {
            try {
                if (mode != Mode.LOADING && speech == null) restartRecognizer()
                if (tts == null) initTts()
                registerCallWatcher()
                checkMemory()
                checkStorage()
                checkBattery()
            } catch (e: Exception) {
                Log.w(TAG, "Health check failed", e)
            }
            handler.postDelayed(this, DeviceProfile.healthIntervalMs(this@AssistantService))
        }
    }

    private fun checkMemory() {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val critical = DeviceProfile.criticalMb(this) * 1024L * 1024L
        val pressure = DeviceProfile.pressureMb(this) * 1024L * 1024L
        if (info.availMem < critical) {
            PhoneOptimizer.optimize(this)
            if (!warnedMemory) {
                warnedMemory = true
                val ar = prefsLang() == "ar"
                say(if (ar) "الذاكرة مكتومة، بنفضّل الموبايل حالا." else "Memory is tight — I'm cleaning up right now.")
            }
        } else if (info.availMem < pressure) {
            PhoneOptimizer.optimize(this)
        } else {
            warnedMemory = false
        }
    }

    private fun checkStorage() {
        val free = StatFs(filesDir.path).availableBytes
        if (free < 500 * 1024 * 1024L && !warnedStorage) {
            warnedStorage = true
            val ar = prefsLang() == "ar"
            say(
                if (ar) "مساحة الموبايل بتخلص، امسح حاجة عشان أكمل شغال من غير مشاكل."
                else "Storage is running low — free some space so I can keep working smoothly."
            )
        }
    }

    private fun checkBattery() {
        val intent = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            ?: return
        val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
        val charging = intent.getIntExtra(
            android.os.BatteryManager.EXTRA_STATUS, -1
        ) == android.os.BatteryManager.BATTERY_STATUS_CHARGING
        if (level >= 0 && scale > 0 && !charging) {
            val pct = level * 100 / scale
            if (pct <= 15 && warnedBatteryAt != pct) {
                warnedBatteryAt = pct
                val ar = prefsLang() == "ar"
                say(
                    if (ar) "البطارية وصلت $pct في المية، يفضل تشحن."
                    else "Battery is at $pct percent — better charge soon."
                )
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundStarted) {
            startAsForeground("Starting...")
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (isRunning) {
            try {
                startForegroundService(Intent(this, AssistantService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Restart after task removal failed", e)
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            if (Build.VERSION.SDK_INT >= 31) {
                callCallback?.let { tm.unregisterTelephonyCallback(it) }
            } else {
                callListener?.let {
                    @Suppress("DEPRECATION")
                    tm.listen(it, PhoneStateListener.LISTEN_NONE)
                }
            }
        } catch (e: Exception) {
        }
        speech?.stop()
        speech?.shutdown()
        recognizer?.close()
        tts?.stop()
        tts?.shutdown()
        try {
            tone?.release()
        } catch (e: Exception) {
        }
        tone = null
        isRunning = false
        super.onDestroy()
    }

    private fun scheduleWatchdog() {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending = PendingIntent.getBroadcast(
            this, 0,
            Intent(this, BootReceiver::class.java).setAction(ACTION_WATCHDOG),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL,
            WATCHDOG_INTERVAL, pending
        )
    }

    private val idleCheck = object : Runnable {
        override fun run() {
            val chat = getSharedPreferences("settings", MODE_PRIVATE)
                .getBoolean("chat_mode", false)
            val timeout = if (chat) CHAT_TIMEOUT_MS else ACTIVE_TIMEOUT_MS
            if (mode == Mode.ACTIVE &&
                SystemClock.elapsedRealtime() - lastActivity > timeout
            ) {
                getSharedPreferences("settings", MODE_PRIVATE)
                    .edit().remove("chat_mode").apply()
                startWakeMode()
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun configureVoice(engine: TextToSpeech) {
        try {
            val voices = engine.voices ?: return
            val english = voices.filter {
                it.locale.language == "en" && !it.isNetworkConnectionRequired
            }
            val best = english
                .sortedWith(
                    compareByDescending<android.speech.tts.Voice> { it.locale.country == "US" }
                        .thenByDescending { it.quality }
                )
                .firstOrNull()
            if (best != null) {
                engine.voice = best
                Log.i(TAG, "Using voice ${best.name} (quality ${best.quality})")
            }
            engine.language = best?.locale ?: Locale.US
            engine.setSpeechRate(0.95f)
            engine.setPitch(1.0f)
        } catch (e: Exception) {
            Log.w(TAG, "Voice configuration failed", e)
            engine.language = Locale.US
        }
    }

    private fun initModel(m: Model) {
        model = m
        startWakeMode()
    }

    private fun startWakeMode() {
        mode = Mode.WAKE
        if (speech == null) {
            restartRecognizer()
        }
        updateNotification("Listening for \"hey ${assistantName()}\"")
    }

    private fun assistantName(): String {
        return getSharedPreferences("settings", MODE_PRIVATE)
            .getString(MainActivity.KEY_NAME, "Mobile AI") ?: "Mobile AI"
    }

    private fun wakeName(): String? {
        val cleaned = assistantName()
            .lowercase(Locale.US)
            .filter { it.isLetter() || it == ' ' }
            .trim()
        return cleaned.ifBlank { null }
    }

    private fun enterActiveMode(trigger: String, fromFinal: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastWakeTrigger < WAKE_COOLDOWN_MS) return
        lastWakeTrigger = now
        mode = Mode.ACTIVE
        lastActivity = now
        beep()
        updateNotification("Listening...")
        if (fromFinal) {
            val command = stripWake(trigger)
            if (command.isNotBlank()) {
                handleCommand(command)
            }
        }
    }

    private fun stripWake(text: String): String {
        val name = wakeName()
        val namePart = name?.let { "|" + Regex.escape(it) } ?: ""
        val wakeRegex = if (prefsLang() == "ar") {
            Regex("^(?:hey|ok|okay|يا)[\\s,:]*(?:phone|assistant|موبايل|تليفون|فون|مساعد$namePart)[\\s,:]*",
                RegexOption.IGNORE_CASE)
        } else {
            Regex("^(?:hey|ok|okay)[\\s,:]*(?:phone|assistant$namePart)[\\s,:]*",
                RegexOption.IGNORE_CASE)
        }
        return wakeRegex.replaceFirst(text.trim(), "")
            .trim()
            .replace(Regex("^(?:please|um|uh)[\\s,:]*"), "")
            .trim()
    }

    private fun restartRecognizer() {
        if (restartingRecognizer) return
        val m = model ?: return
        restartingRecognizer = true
        speech?.stop()
        speech?.shutdown()
        speech = null
        recognizer?.close()
        recognizer = null
        Thread {
            var rec: Recognizer? = null
            var svc: SpeechService? = null
            var failure: Exception? = null
            try {
                rec = Recognizer(m, SAMPLE_RATE)
                svc = SpeechService(rec, SAMPLE_RATE)
            } catch (e: Exception) {
                failure = e
                try {
                    rec?.close()
                } catch (e2: Exception) {
                }
            }
            handler.post {
                restartingRecognizer = false
                if (failure != null) {
                    Log.w(TAG, "Recognizer init failed, retrying", failure)
                    recognizerRetries++
                    val delay = if (recognizerRetries <= 5) {
                        recognizerRetries * 2000L
                    } else {
                        updateNotification("Voice engine busy — retrying soon")
                        30_000L
                    }
                    if (recognizerRetries > 5) recognizerRetries = 0
                    handler.postDelayed({ if (mode != Mode.LOADING) restartRecognizer() }, delay)
                    return@post
                }
                if (mode == Mode.LOADING) {
                    try {
                        rec?.close()
                        svc?.stop()
                        svc?.shutdown()
                    } catch (e: Exception) {
                    }
                    return@post
                }
                recognizer = rec
                speech = svc
                recognizerRetries = 0
                try {
                    svc?.startListening(this@AssistantService)
                } catch (e: Exception) {
                    Log.w(TAG, "startListening failed, retrying", e)
                    handler.postDelayed({ restartRecognizer() }, 2000L)
                }
            }
        }.start()
    }

    private fun resumeListening() {
        if (mode == Mode.LOADING) return
        if (speaking) return
        restartRecognizer()
    }

    private fun extractText(json: String, key: String): String {
        return try {
            JSONObject(json).optString(key).trim()
        } catch (e: Exception) {
            ""
        }
    }

    override fun onPartialResult(hypothesis: String) {
        val text = try {
            extractText(hypothesis, "partial")
        } catch (e: Exception) {
            Log.w(TAG, "partial parse failed", e)
            return
        }
        try {
        when (mode) {
            Mode.WAKE -> if (isWakePhrase(text)) enterActiveMode(text, fromFinal = false)
            Mode.ACTIVE -> lastActivity = SystemClock.elapsedRealtime()
            Mode.LOADING -> Unit
        }
        } catch (e: Exception) {
            Log.w(TAG, "partial handling failed", e)
        }
    }

    override fun onResult(hypothesis: String) {
        handleFinal(hypothesis)
    }

    override fun onFinalResult(hypothesis: String) {
        handleFinal(hypothesis)
    }

    private fun handleFinal(json: String) {
        val text = extractText(json, "text")
        val now = SystemClock.elapsedRealtime()
        when (mode) {
            Mode.WAKE -> if (isWakePhrase(text)) enterActiveMode(text, fromFinal = true)
            Mode.ACTIVE -> {
                lastActivity = now
                val command = stripWake(text)
                if (command.isNotBlank() &&
                    !(command == lastHandled && now - lastHandledAt < DUPLICATE_WINDOW_MS)
                ) {
                    lastHandled = command
                    lastHandledAt = now
                    handleCommand(command)
                }
            }
            Mode.LOADING -> Unit
        }
    }

    override fun onError(e: Exception) {
        Log.e(TAG, "Recognition error", e)
        handler.postDelayed({ resumeListening() }, 500)
    }

    override fun onTimeout() {
        handler.postDelayed({ resumeListening() }, 300)
    }

    private fun isWakePhrase(text: String): Boolean {
        val lowered = text.lowercase(Locale.US)
        val name = wakeName()
        val namePart = name?.let { "|" + Regex.escape(it) } ?: ""
        return if (prefsLang() == "ar") {
            Regex("(?:hey|ok|ya|يا)\\s*(?:phone|assistant|موبايل|تليفون|فون|مساعد$namePart)")
                .containsMatchIn(lowered)
        } else {
            Regex("(hey|ok)\\s*(phone|assistant$namePart)")
                .containsMatchIn(lowered)
        }
    }

    private fun handleCommand(text: String) {
        val reply = try {
            brain?.handle(text) ?: ""
        } catch (e: Exception) {
            Log.e(TAG, "Command failed", e)
            if (prefsLang() == "ar") {
                "حصلت مشكلة بسيطة، عدلتها بنفسي وأنا شغال عادي."
            } else {
                "I hit a small snag, fixed it myself, and I'm still here."
            }
        }
        log("Heard: $text")
        if (reply.isNotBlank()) {
            say(reply)
        }
    }

    private fun say(text: String) {
        log("AI: $text")
        if (!ttsReady || tts == null) return
        val lang = prefsLang()
        if (lang != ttsLang) {
            ttsLang = lang
            configureLanguage(tts!!, lang)
        }
        speech?.stop()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply-$text")
    }

    private fun beep() {
        try {
            if (tone == null) {
                tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            }
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        } catch (e: Exception) {
            Log.w(TAG, "Beep failed", e)
        }
    }

    private fun log(line: String) {
        sendBroadcast(
            Intent(MainActivity.ACTION_LOG)
                .setPackage(packageName)
                .putExtra(MainActivity.EXTRA_LOG, line)
        )
        Thread {
            try {
                val dir = getExternalFilesDir(null) ?: return@Thread
                val f = File(dir, "activity.log")
                val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
                f.appendText(stamp + " " + line + "\n")
                if (f.length() > 200_000L) {
                    val text = f.readText()
                    f.writeText(text.substring(text.length - 100_000))
                }
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun startAsForeground(text: String) {
        val notification = buildNotification(text)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIF_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            foregroundStarted = true
            fgRetries = 0
        } catch (e: Exception) {
            Log.w(TAG, "Foreground start failed, retrying", e)
            if (fgRetries < 5) {
                fgRetries++
                handler.postDelayed({ startAsForeground(text) }, fgRetries * 4000L)
            } else {
                stopSelf()
            }
        }
    }

    private fun updateNotification(text: String) {
        notifications.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        return Notification.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Mobile AI")
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    private fun registerCallWatcher() {
        if (callWatcherRegistered) return
        if (checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        onPhoneStateChanged(state)
                    }
                }
                callCallback = callback
                tm.registerTelephonyCallback(ContextCompat.getMainExecutor(this), callback)
            } else {
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        onPhoneStateChanged(state)
                    }
                }
                callListener = listener
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            }
            callWatcherRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Call watcher registration failed", e)
        }
    }

    private fun onPhoneStateChanged(state: Int) {
        if (state == TelephonyManager.CALL_STATE_RINGING) {
            announceIncomingCall()
        } else {
            announcedRinging = false
        }
    }

    private fun announceIncomingCall() {
        if (announcedRinging) return
        announcedRinging = true
        val ar = prefsLang() == "ar"
        say(
            if (ar) "في اتصال داخل. قول: رد على الاتصال، أو: ارفضه."
            else "Incoming call. Say: answer the call, or: decline it."
        )
    }

    companion object {
        private const val TAG = "AssistantService"
        private const val SAMPLE_RATE = 16000.0f
        private const val NOTIF_ID = 1
        private const val CHANNEL_STATUS = "status"
        private const val CHANNEL_ALERTS = "alerts"
        private const val ACTIVE_TIMEOUT_MS = 10_000L
        private const val WAKE_COOLDOWN_MS = 2_000L
        private const val DUPLICATE_WINDOW_MS = 3_000L
    private const val CHAT_TIMEOUT_MS = 90_000L

        @Volatile
        var isRunning = false

        const val ACTION_WATCHDOG = "com.minerunner.mobileai.WATCHDOG"
        private const val WATCHDOG_INTERVAL = AlarmManager.INTERVAL_FIFTEEN_MINUTES
    }
}
