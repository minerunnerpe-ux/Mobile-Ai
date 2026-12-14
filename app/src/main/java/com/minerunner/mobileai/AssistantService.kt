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
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
import java.io.IOException
import java.util.Locale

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
    private lateinit var notifications: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        notifications = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_STATUS, "Assistant status", NotificationManager.IMPORTANCE_LOW)
        )
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Timers and reminders", NotificationManager.IMPORTANCE_DEFAULT)
        )
        startAsForeground("Starting...")
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.let { engine ->
                    configureVoice(engine)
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
            }
        }
        brain = Brain(this, handler) { say(it) }
        scheduleWatchdog()
        val shared = ModelHolder.model
        if (shared != null) {
            initModel(shared)
        } else {
            unpackModel()
        }
        handler.postDelayed(idleCheck, 1000)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        speech?.stop()
        speech?.shutdown()
        recognizer?.close()
        tts?.stop()
        tts?.shutdown()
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
            if (mode == Mode.ACTIVE &&
                SystemClock.elapsedRealtime() - lastActivity > ACTIVE_TIMEOUT_MS
            ) {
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

    private fun unpackModel() {
        ModelHolder.unpack(
            this,
            { m: Model -> initModel(m) },
            { msg: String ->
                Log.e(TAG, "Model unpack failed: $msg")
                updateNotification("Voice error — retrying automatically")
                stopSelf()
            })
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
        val wakeRegex = if (name != null) {
            Regex("^(?:hey|ok|okay)[\\s,:]*(?:phone|assistant|${Regex.escape(name)})[\\s,:]*",
                RegexOption.IGNORE_CASE)
        } else {
            Regex("^(?:hey|ok|okay)[\\s,:]*(?:phone|assistant)[\\s,:]*",
                RegexOption.IGNORE_CASE)
        }
        return wakeRegex.replaceFirst(text.trim(), "")
            .trim()
            .replace(Regex("^(?:please|um|uh)[\\s,:]*"), "")
            .trim()
    }

    private fun restartRecognizer() {
        speech?.stop()
        speech?.shutdown()
        recognizer?.close()
        val m = model ?: return
        recognizer = Recognizer(m, SAMPLE_RATE)
        speech = SpeechService(recognizer!!, SAMPLE_RATE)
        speech?.startListening(this)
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
        val text = extractText(hypothesis, "partial")
        when (mode) {
            Mode.WAKE -> if (isWakePhrase(text)) enterActiveMode(text, fromFinal = false)
            Mode.ACTIVE -> lastActivity = SystemClock.elapsedRealtime()
            Mode.LOADING -> Unit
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
        return if (name != null) {
            Regex("(hey|ok)\\s*(phone|assistant|${Regex.escape(name)})")
                .containsMatchIn(lowered)
        } else {
            Regex("(hey|ok)\\s*(phone|assistant)").containsMatchIn(lowered)
        }
    }

    private fun handleCommand(text: String) {
        val reply = brain?.handle(text) ?: ""
        log("Heard: $text")
        if (reply.isNotBlank()) {
            say(reply)
        }
    }

    private fun say(text: String) {
        log("AI: $text")
        if (!ttsReady || tts == null) return
        speech?.stop()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply-$text")
    }

    private fun beep() {
        try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 80)
                .startTone(ToneGenerator.TONE_PROP_BEEP, 150)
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
    }

    private fun startAsForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIF_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIF_ID, notification)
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

    companion object {
        private const val TAG = "AssistantService"
        private const val SAMPLE_RATE = 16000.0f
        private const val NOTIF_ID = 1
        private const val CHANNEL_STATUS = "status"
        private const val CHANNEL_ALERTS = "alerts"
        private const val ACTIVE_TIMEOUT_MS = 10_000L
        private const val WAKE_COOLDOWN_MS = 2_000L
        private const val DUPLICATE_WINDOW_MS = 3_000L

        @Volatile
        var isRunning = false

        const val ACTION_WATCHDOG = "com.minerunner.mobileai.WATCHDOG"
        private const val WATCHDOG_INTERVAL = AlarmManager.INTERVAL_FIFTEEN_MINUTES
    }
}
