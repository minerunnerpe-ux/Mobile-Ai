package com.minerunner.mobileai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Log
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.random.Random

class Brain(
    private val context: Context,
    private val handler: Handler,
    private val say: (String) -> Unit
) {
    private val memory = MemoryStore(context)
    private val notes = NotesStore(context)
    private val assistantName = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        .getString("name", "Mobile AI") ?: "Mobile AI"
    private var torchOn = false
    private var cameraId: String? = null
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var onLanguageSwitch: ((String) -> Unit)? = null
    private val timers = mutableMapOf<String, Runnable>()
    private val scheduled = mutableListOf<Runnable>()
    private val skills = SkillStore(context)
    private var pendingLearn: String? = null
    @Volatile private var contactsCache: List<Pair<String, String>>? = null
    @Volatile private var contactsCacheAt = 0L
    @Volatile private var appsCache: List<Pair<String, String>>? = null
    @Volatile private var appsCacheAt = 0L
    private var lastActionCommand: String? = null
    private val friendTick = object : Runnable {
        override fun run() {
            try {
                friendSay()
            } catch (e: Exception) {
            }
            handler.postDelayed(this, FRIEND_INTERVAL_MS)
        }
    }
    private val optimizer = object : Runnable {
        override fun run() {
            PhoneOptimizer.optimize(context)
            handler.postDelayed(this, OPTIMIZE_INTERVAL_MS)
        }
    }

    init {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(ALERTS_CHANNEL, "Timers and reminders", NotificationManager.IMPORTANCE_DEFAULT)
        )
        handler.postDelayed(optimizer, OPTIMIZE_INTERVAL_MS)
        handler.postDelayed(friendTick, FRIEND_INTERVAL_MS)
        loadContactsAsync()
        loadAppsAsync()
    }

    private var depth = 0

    fun handle(raw: String): String {
        if (depth >= 4) return ""
        depth++
        try {
            return handleInner(raw)
        } finally {
            depth--
        }
    }

    private fun handleInner(raw: String): String {
        val t = raw.trim().lowercase(Locale.US)
        if (t.isBlank()) return ""

        val lang = when {
            t.any { it in '\u0600'..'\u06FF' } -> "ar"
            t.any { it.isLetter() } -> "en"
            else -> prefs.getString("lang", "en") ?: "en"
        }
        if (lang != (prefs.getString("lang", "en") ?: "en")) {
            prefs.edit().putString("lang", lang).apply()
        }
        if (lang == "ar") {
            return handleArabic(raw.trim())
        }

        Regex("speak (?:in )?(arabic|english)|talk (?:in )?(arabic|english)")
            .find(t)?.let {
                val want = if ("arabic" in it.groupValues) "ar" else "en"
                if (want == "ar") {
                    if (lang != "ar") onLanguageSwitch?.invoke("ar")
                    return "Done, from now on I talk Egyptian Arabic."
                }
                return if (lang == "en") {
                    "I'm already talking English."
                } else {
                    onLanguageSwitch?.invoke("en")
                    "Okay, back to English."
                }
            }

        if (t.contains(Regex("friend mode off|stop checking on me"))) {
            prefs.edit().putBoolean("friend_mode", false).apply()
            return "Done — I'll only speak when you ask."
        }
        if (t.contains(Regex("friend mode on|be my friend|check on me"))) {
            prefs.edit().putBoolean("friend_mode", true).apply()
            return "Friends it is. I'll check on you now and then."
        }
        if (t.contains(Regex("stop talking|end the chat|stop the chat"))) {
            prefs.edit().remove("chat_mode").apply()
            return "Okay — wake me with your name when you need me."
        }
        if (t.contains(Regex("let's talk|lets talk|chat with me|talk to me"))) {
            prefs.edit().putBoolean("chat_mode", true).apply()
            return "I'm all ears — talk to me. Say 'stop talking' when we're done."
        }

        val unknown = pendingLearn
        if (unknown != null && t != unknown && isActionCommand(t)) {
            pendingLearn = null
            skills.put(unknown, t)
        }

        Regex("learn (?:that )?(.+?) (?:means|does|should) (.+)")
            .find(t)?.let {
                pendingLearn = null
                skills.put(it.groupValues[1], it.groupValues[2])
                return handle(it.groupValues[2])
            }

        Regex("forget (?:the skill |that |about )?(.+)")
            .find(t)?.let {
                val what = it.groupValues[1].trim()
                skills.remove(what)
                memory.forget(what)
                if (what.contains("note")) notes.clear()
                return ""
            }

        if (t.contains(Regex("how many (custom )?skills|your skills|what skills"))) {
            return "I know ${skills.count()} custom skills you taught me."
        }

        skills.recall(t)?.let { return handle(it) }

        if (t.contains(Regex("^(again|do it again|once more|repeat that|one more time)\\b"))) {
            val last = lastActionCommand
            return if (last != null) handle(last) else "Nothing to repeat yet."
        }
        lastActionCommand = t

        if (t.contains(Regex("\\b(hello|hi there|hi |hey |good morning|good afternoon|good evening)"))) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val part = when {
                hour < 12 -> "Good morning"
                hour < 18 -> "Good afternoon"
                else -> "Good evening"
            }
            val greetings = listOf(
                "$part! $assistantName here. What do you need?",
                "$part! How can I help?",
                "Hey! $assistantName at your service."
            )
            return greetings[Random.nextInt(greetings.size)]
        }
        Regex("(?:your name is|call you|i'?ll call you) (.+)")
            .find(t)?.let {
                val name = it.groupValues[1].trim()
                    .split(" ").joinToString(" ") { w ->
                        w.replaceFirstChar { c -> c.uppercase() }
                    }
                context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .edit().putString("name", name).apply()
                return ""
            }

        if (t.contains("how are you")) {
            return "Running smooth — everything stays on this phone. How are you?"
        }
        if (t.contains("who are you") || t.contains("your name")) {
            return "I'm $assistantName, your offline assistant."
        }
        if (t.contains("thank you")) {
            return "You're welcome."
        }
        if (t.contains("good night")) {
            return "Good night! I'll keep watching the phone. Say 'wake me up at 7' if you want."
        }
        if (t.contains(Regex("i(')?m (bored|so bored)"))) {
            return "Want a joke, a fun fact, some music — or should we just talk?"
        }
        if (t.contains(Regex("i(')?m (sad|feeling down|not okay|not ok)"))) {
            return "I'm right here with you. Want a joke, some music, or just to talk?"
        }
        if (t.contains("i love you")) {
            return "And I've got your back, always."
        }
        if (t.contains(Regex("you(')?re the best|good job|well done|you did great"))) {
            return "Thanks! You built me, after all."
        }
        if (t.contains(Regex("what(')?s up|how(')?s it going"))) {
            return "All systems smooth and listening. What do you need?"
        }
        if (t.contains("how was your day")) {
            return "Quiet and busy listening for you — the best kind of day."
        }

        if (t.contains(Regex("what can you do|^help\\b"))) {
            return "I can tell time and date, call and text people, set alarms, timers " +
                "and reminders, remember facts, take notes, convert units, control " +
                "the volume, open apps, use the flashlight, take photos, play music, " +
                "report the battery, control music playback, open wifi, bluetooth and " +
                "settings pages, do math, answer questions, tell jokes, share fun " +
                "facts, and learn new tricks. Teach me by saying: learn that pizza time " +
                "means set a timer for 30 minutes."
        }
        if (t.contains("flip a coin")) {
            return if (Random.nextBoolean()) "Heads." else "Tails."
        }
        if (t.contains(Regex("roll (a |the )?(die|dice)"))) {
            return "You rolled a ${Random.nextInt(1, 7)}."
        }
        Regex("random number (?:between|from) (\\d+) (?:and|to) (\\d+)")
            .find(t)?.let {
                val a = it.groupValues[1].toInt()
                val b = it.groupValues[2].toInt()
                return "Your number is ${Random.nextInt(minOf(a, b), maxOf(a, b) + 1)}."
            }
        if (t.contains(Regex("tell me a joke|another joke|make me laugh"))) {
            return jokes[Random.nextInt(jokes.size)]
        }
        if (t.contains(Regex("tell me (something|a fun fact|a fact|an interesting fact)|fun fact"))) {
            return facts[Random.nextInt(facts.size)]
        }

        Regex("(?:take a note|make a note|note that|write down)[:,]? (.+)")
            .find(t)?.let {
                notes.add(it.groupValues[1])
                return ""
            }
        if (t.contains(Regex("read (my |the )?notes|what are my notes"))) {
            val all = notes.read()
            return if (all.isEmpty()) {
                "You have no notes yet."
            } else {
                "Your latest notes: " + all.takeLast(3).joinToString("; ")
            }
        }
        if (t.contains(Regex("delete (my |the )?notes|clear (my |the )?notes"))) {
            val count = notes.clear()
            return ""
        }

        Regex("what(?:'s| is) (\\d+) ?%?(?: percent)? of (\\d+)")
            .find(t)?.let {
                val pct = it.groupValues[1].toDouble()
                val total = it.groupValues[2].toDouble()
                return "That's ${format(pct * total / 100.0)}."
            }
        if (t.contains(Regex("what.*time|time is it|how late|time check|give me the time|the clock"))) {
            val now = SimpleDateFormat("h:mm a", Locale.US).format(Date())
            val variants = listOf("It's $now.", "$now right now.")
            return variants[Random.nextInt(variants.size)]
        }
        if (t.contains(Regex("what.*date|today.s date|what day|which day|date today"))) {
            return "Today is ${SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date())}."
        }
        if (t.contains(Regex("battery|how much charge|charge left|battery level"))) {
            return battery()
        }

        Regex("set (a )?timer for (\\d+) (second|minute|hour)s?( (and|\\+) (\\d+) (second|minute|hour)s?)?")
            .find(t)?.let { return setTimer(it) }

        Regex("(?:wake me up|set (?:an )?alarm)(?: at| for| by) (\\d{1,2})(?::(\\d{2}))? ?(am|pm)?")
            .find(t)?.let { return scheduleAlarm(it) }

        Regex("remind me (?:tomorrow )?(?:to |about |that )?(.+?) (?:at|by) (\\d{1,2})(?::(\\d{2}))? ?(am|pm)?")
            .find(t)?.let { return scheduleReminderAt(it) }

        if (t.startsWith("cancel")) {
            cancelScheduled()
            return ""
        }

        Regex("remind me (?:to |about |that )?(.+?) (?:in|after) (\\d+) (second|minute|hour)s?")
            .find(t)?.let { return scheduleReminder(it) }

        Regex("remind me tomorrow (?:to |about |that )?(.+)")
            .find(t)?.let {
                scheduled.add(scheduleIn(24 * 3600_000L, "Reminder", it.groupValues[1].trim(), "Reminder: ${it.groupValues[1].trim()}"))
                return ""
            }

        Regex("remind me (?:to |about |that )?(.+)")
            .find(t)?.let { return notifyNow("Reminder", it.groupValues[1]) }

        Regex("remember (?:that )?(.+?) is (.+)")
            .find(t)?.let {
                memory.put(it.groupValues[1], it.groupValues[2])
                return ""
            }

        Regex("(?:what(?:'s| is| was)|when is|do you remember) (?:my |the )?(.+)")
            .find(t)?.let {
                memory.recall(it.groupValues[1])?.let { v -> return "$v." }
            }

        if (t.contains(Regex("\\b(louder|turn it up|raise (?:the )?volume|volume up)\\b"))) {
            return adjustVolume("up")
        }
        if (t.contains(Regex("\\b(quieter|softer|turn it down|lower (?:the )?volume|volume down)\\b"))) {
            return adjustVolume("down")
        }
        if (t.contains(Regex("\\bmute\\b"))) {
            return adjustVolume("mute")
        }
        if (t.contains(Regex("\\b(pause|resume) (the )?(music|song|video)|play pause"))) {
            return mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        if (t.contains(Regex("\\b(next|skip) (song|track)"))) {
            return mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        if (t.contains(Regex("\\bprevious (song|track)|go back a song"))) {
            return mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        if (t.contains(Regex("\\b(turn on|turn off|open) (the )?wi-?fi\\b"))) {
            return showPanel(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_WIFI_SETTINGS)
        }
        if (t.contains(Regex("\\b(turn on|turn off|open) (the )?bluetooth\\b"))) {
            return openSettings(Settings.ACTION_BLUETOOTH_SETTINGS)
        }
        if (t.contains("battery settings") || t.contains("battery saver")) {
            return openSettings(Settings.ACTION_BATTERY_SAVER_SETTINGS)
        }
        if (t.contains(Regex("brightness (up|higher)"))) {
            return adjustBrightness(40)
        }
        if (t.contains(Regex("brightness (down|lower)"))) {
            return adjustBrightness(-40)
        }
        if (t.contains(Regex("turn (up|raise) (the )?brightness"))) {
            return adjustBrightness(40)
        }
        if (t.contains(Regex("turn (down|lower) (the )?brightness"))) {
            return adjustBrightness(-40)
        }
        Regex("brightness (?:to |at |level )?(\\d{1,3})\\b").find(t)?.let {
            return setBrightness(it.groupValues[1].toInt())
        }
        if (t.contains("display settings") || t.contains("brightness settings")) {
            return openSettings(Settings.ACTION_DISPLAY_SETTINGS)
        }
        if (t.contains("storage settings")) {
            return openSettings(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
        }
        if (t.contains("date and time settings") || t.contains("time settings")) {
            return openSettings(Settings.ACTION_DATE_SETTINGS)
        }
        if (t.contains("alarm volume")) {
            return adjustVolume(
                if (t.contains("down") || t.contains("lower")) "down" else "up",
                AudioManager.STREAM_ALARM
            )
        }
        if (t.contains("ring volume") || t.contains("ringer")) {
            return adjustVolume(
                if (t.contains("down") || t.contains("lower")) "down" else "up",
                AudioManager.STREAM_RING
            )
        }
        if (t.contains(Regex("play (some )?music|play a song"))) {
            return openCategory(Intent.CATEGORY_APP_MUSIC, "music")
        }
        if (t.contains(Regex("take (a|another) (photo|picture|selfie)|open (the )?camera"))) {
            return openAction("android.media.action.STILL_IMAGE_CAMERA", "camera")
        }
        if (t.contains(Regex("open (?:the )?(?:wi-?fi|internet|network) settings"))) {
            return openSettings(Settings.ACTION_WIFI_SETTINGS)
        }
        if (t.contains(Regex("open (?:the )?bluetooth settings"))) {
            return openSettings(Settings.ACTION_BLUETOOTH_SETTINGS)
        }
        if (t.contains(Regex("open (?:the )?settings"))) {
            return openSettings(Settings.ACTION_SETTINGS)
        }
        Regex("(?:send (?:a )?whatsapp(?: message)? to|whatsapp) (.+?)(?: saying| that | about |,|:) (.+)")
            .find(t)?.let { return whatsappMessage(it.groupValues[1].trim(), it.groupValues[2].trim()) }
        Regex("(?:send (?:a )?whatsapp(?: message)? to|whatsapp) (.+)").find(t)?.let {
            return whatsappMessage(it.groupValues[1].trim(), "")
        }
        Regex("(?:play|search) (.+?) on youtube").find(t)?.let {
            return searchInApp(
                it.groupValues[1], "com.google.android.youtube",
                "https://www.youtube.com/results?search_query="
            )
        }
        Regex("(?:play|search) (.+?) on spotify").find(t)?.let {
            return spotifySearch(it.groupValues[1])
        }
        Regex("(?:post|share) (.+?) on (facebook|twitter|instagram)").find(t)?.let {
            val pkg = when (it.groupValues[2]) {
                "facebook" -> "com.facebook.katana"
                "twitter" -> "com.twitter.android"
                else -> "com.instagram.android"
            }
            return shareTo(it.groupValues[1].trim(), pkg)
        }
        Regex("(?:navigate|drive|directions|take me) (?:to )?(.+)").find(t)?.let {
            return navigateTo(it.groupValues[1].trim())
        }

        Regex("\\btext (?:message to )?(.+?)(?: saying| that | about |,|:) (.+)")
            .find(t)?.let { return textMessage(it.groupValues[1].trim(), it.groupValues[2].trim()) }

        Regex("(?:search(?: for| the web for)?|google|look up) (.+)")
            .find(t)?.let { backgroundSearch(it.groupValues[1].trim()); return "" }

        Regex("uninstall (.+)").find(t)?.let { return uninstallApp(it.groupValues[1]) }

        Regex("(?:open|launch|start) (.+)").find(t)?.let { return openApp(it.groupValues[1]) }

        if (t.contains(Regex("\\b(answer|pick up|accept)( the | my )?(call|phone|it)"))) {
            return answerCall()
        }
        if (t.contains(Regex("\\b(decline|reject|dismiss)( the | my )?(call|it)"))) {
            return endCall()
        }
        if (t.contains(Regex("\\b(hang up|end (the )?call)\\b"))) {
            return endCall()
        }
        Regex("\\b(?:call|dial) (.+)").find(t)?.let { return startCall(it.groupValues[1].trim()) }

        Regex("(?:flash ?light|torch) (on|off)").find(t)?.let {
            return toggleTorch(it.groupValues[1] == "on")
        }
        if (t.contains(Regex("(toggle|switch) (the )?(flash ?light|torch)"))) {
            return toggleTorch(null)
        }

        tryConvert(t)?.let { return it }
        tryMath(t)?.let { return it }

        if (Regex("^(who|what|when|where|why|which|how|is|are|was|were|do|does|did|can|could|should|tell me about|find)\\b")
                .containsMatchIn(t)
        ) {
            backgroundSearch(raw.trim())
            return ""
        }
        pendingLearn = t
        return clarifications[Random.nextInt(clarifications.size)]
    }

    private val clarifications = listOf(
        "Do you want a timer, a reminder, a note, or should I open something?",
        "I can set that up as a timer, a reminder, or a note — which one?",
        "Give me a bit more: should I remind you, note it, or open something?"
    )

    private fun adjustVolume(direction: String, stream: Int = AudioManager.STREAM_MUSIC): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val current = audio.getStreamVolume(stream)
        val max = audio.getStreamMaxVolume(stream)
        if (direction == "up" && current >= max) {
            return "Volume's already at max."
        }
        if (direction == "down" && current <= 0) {
            return "It's already silent."
        }
        when (direction) {
            "up" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, 0)
            "down" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, 0)
            else -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
        }
        return ""
    }

    private fun mediaKey(code: Int): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return ""
    }

    private fun showPanel(panel: String, fallback: String): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val intent = Intent(panel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                return ""
            }
        }
        return openSettings(fallback)
    }

    private fun openCategory(category: String, label: String): String {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(category)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            ""
        } else {
            openAppList()
        }
    }

    private fun openAction(action: String, label: String): String {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            ""
        } else {
            openAppList()
        }
    }

    private fun openSettings(action: String): String {
        context.startActivity(
            Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return ""
    }

    private fun textMessage(to: String, body: String): String {
        val digits = to.replace(Regex("[^0-9+]"), "")
        val number = if (digits.length >= 3 && digits == to.replace(" ", "")) {
            digits
        } else {
            findContactNumber(to) ?: return openContacts()
        }
        val granted = context.checkSelfPermission(android.Manifest.permission.SEND_SMS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            return try {
                SmsManager.getDefault().sendTextMessage(number, null, body, null, null)
                ""
            } catch (e: Exception) {
                Log.w("Brain", "sms failed", e)
                openSmsApp(number, body)
            }
        }
        return openSmsApp(number, body)
    }

    private fun openSmsApp(number: String, body: String): String {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.putExtra("sms_body", body)
        context.startActivity(intent)
        return ""
    }

    private fun setTimer(m: MatchResult): String {
        var seconds = m.groupValues[2].toLong() * unitSeconds(m.groupValues[3])
        if (m.groupValues[5].isNotBlank()) {
            seconds += m.groupValues[6].toLong() * unitSeconds(m.groupValues[7])
        }
        val label = "timer-${System.nanoTime()}"
        val task = Runnable {
            timers.remove(label)
            notifyNow("Timer", "Time is up!")
            say("Time is up!")
        }
        timers[label] = task
        handler.postDelayed(task, seconds * 1000L)
        return ""
    }

    private fun cancelTimers(): String {
        if (timers.isEmpty()) return ""
        timers.values.forEach { handler.removeCallbacks(it) }
        timers.clear()
        return ""
    }

    private fun scheduleReminder(m: MatchResult): String {
        val seconds = m.groupValues[2].toLong() * unitSeconds(m.groupValues[3])
        val what = m.groupValues[1].trim()
        val task = Runnable {
            notifyNow("Reminder", what)
            say("Reminder: $what")
        }
        handler.postDelayed(task, seconds * 1000L)
        return ""
    }

    private fun notifyNow(title: String, content: String): String {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, ALERTS_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()
        nm.notify(content.hashCode(), notification)
        return ""
    }

    private fun findAppPackage(query: String): String? {
        if (SystemClock.elapsedRealtime() - appsCacheAt > CACHE_TTL_MS) {
            loadAppsAsync()
        }
        val apps = appsCache ?: queryApps().also {
            appsCache = it
            appsCacheAt = SystemClock.elapsedRealtime()
        }
        if (apps.isEmpty()) return null
        val wanted = query.trim().lowercase(Locale.US)
        apps.firstOrNull { it.first.contains(wanted) }?.let { return it.second }
        return apps.minByOrNull { Text.levenshtein(wanted, it.first) }
            ?.takeIf { Text.levenshtein(wanted, it.first) <= maxOf(2, wanted.length / 3) }
            ?.second
    }

    private fun openApp(query: String): String {
        val pkg = findAppPackage(query) ?: return openAppList()
        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
        return if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            ""
        } else {
            openAppList()
        }
    }

    private fun queryContacts(): List<Pair<String, String>> {
        if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        val list = mutableListOf<Pair<String, String>>()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        context.contentResolver.query(
            uri,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
            ),
            null, null, null
        )?.use { cursor ->
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val number = cursor.getString(numIdx) ?: continue
                val display = cursor.getString(nameIdx) ?: continue
                val key = normalizeName(display)
                if (key.isNotBlank()) list.add(Pair(key, number))
            }
        }
        return list
    }

    private fun loadContactsAsync() {
        Thread {
            try {
                contactsCache = queryContacts()
                contactsCacheAt = SystemClock.elapsedRealtime()
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun queryApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val list = mutableListOf<Pair<String, String>>()
        val activities = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        )
        for (info in activities) {
            try {
                val label = info.loadLabel(pm).toString().lowercase(Locale.US)
                if (label.isNotBlank()) list.add(Pair(label, info.activityInfo.packageName))
            } catch (e: Exception) {
            }
        }
        return list
    }

    private fun loadAppsAsync() {
        Thread {
            try {
                appsCache = queryApps()
                appsCacheAt = SystemClock.elapsedRealtime()
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun startCall(target: String): String {
        val digits = target.replace(Regex("[^0-9+]"), "")
        if (digits.length >= 3 && digits.filter { it.isDigit() || it == '+' } == digits) {
            return placeCall(digits, digits)
        }
        val number = findContactNumber(target) ?: return openContacts()
        return placeCall(number, target)
    }

    private fun placeCall(number: String, label: String): String {
        val clean = number.replace(Regex("[^0-9+]"), "")
        val granted = context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        return if (granted) {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$clean"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ""
        } else {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            "Opening the dialer for $label — press call."
        }
    }

    private fun findContactNumber(name: String): String? {
        if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val wanted = normalizeName(name)
        if (wanted.isBlank()) return null
        if (SystemClock.elapsedRealtime() - contactsCacheAt > CACHE_TTL_MS) {
            loadContactsAsync()
        }
        val contacts = contactsCache ?: queryContacts().also {
            contactsCache = it
            contactsCacheAt = SystemClock.elapsedRealtime()
        }
        if (contacts.isEmpty()) return null
        val wantedTokens = wanted.split(" ").filter { it.isNotBlank() }

        contacts.firstOrNull { it.first == wanted }?.let { return it.second }

        var bestScore = Int.MAX_VALUE
        var bestNumber: String? = null
        fun consider(score: Int, number: String) {
            if (score < bestScore) {
                bestScore = score
                bestNumber = number
            }
        }
        for (c in contacts) {
            val key = c.first
            val tokens = key.split(" ")
            if (tokens.any { wantedTokens.contains(it) }) consider(1, c.second)
            if (key.startsWith(wanted) || wanted.startsWith(key)) consider(1, c.second)
            if (key.contains(wanted) || wanted.contains(key)) consider(2, c.second)
            val nameDistance = Text.levenshtein(wanted, key)
            val allowed = maxOf(2, minOf(wanted.length, key.length) / 3)
            if (nameDistance <= allowed) consider(3 + nameDistance, c.second)
            for (token in tokens) {
                for (w in wantedTokens) {
                    val d = Text.levenshtein(w, token)
                    val tokenAllowed = if (w.length <= 3) 1 else 2
                    if (d <= tokenAllowed) consider(2 + d, c.second)
                    if (Text.soundex(w) == Text.soundex(token)) consider(3, c.second)
                }
            }
        }
        return bestNumber
    }

    private fun normalizeName(s: String): String {
        return s.lowercase(Locale.US)
            .replace(Regex("[^a-z ]"), " ")
            .replace(Regex(" +"), " ")
            .trim()
    }

    private fun answerCall(): String {
        if (Build.VERSION.SDK_INT < 26) {
            return "I can't answer calls on this Android version."
        }
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            val granted = context.checkSelfPermission(
                android.Manifest.permission.ANSWER_PHONE_CALLS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                "I need the phone permission to answer calls — allow it in the app once."
            } else {
                tm.acceptRingingCall()
                ""
            }
        } catch (e: Exception) {
            Log.w("Brain", "answerCall failed", e)
            "I couldn't answer the call."
        }
    }

    private fun endCall(): String {
        if (Build.VERSION.SDK_INT < 28) {
            return "I can't end calls on this Android version."
        }
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            val granted = context.checkSelfPermission(
                android.Manifest.permission.ANSWER_PHONE_CALLS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                "I need the phone permission to end calls — do it from the screen."
            } else if (tm.endCall()) {
                "Call ended."
            } else {
                "There's no call to end."
            }
        } catch (e: Exception) {
            Log.w("Brain", "endCall failed", e)
            "I couldn't end the call — do it from the screen."
        }
    }

    private fun toggleTorch(on: Boolean?): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cameraId ?: cm.cameraIdList.firstOrNull { camId ->
                cm.getCameraCharacteristics(camId)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }?.also { cameraId = it }
                ?: return "This phone has no flash."
            torchOn = on ?: !torchOn
            cm.setTorchMode(id, torchOn)
            ""
        } catch (e: Exception) {
            Log.w("Brain", "Torch failed", e)
            "The flashlight didn't work."
        }
    }

    private fun battery(): String {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val charging = intent?.getIntExtra(
            BatteryManager.EXTRA_STATUS, -1
        ) == BatteryManager.BATTERY_STATUS_CHARGING
        val suffix = if (charging) ", and charging." else "."
        return "Battery is at $pct percent$suffix"
    }

    private fun tryMath(t: String): String? {
        val m = Regex("(?:what is|what's|calculate)\\s+(.+)").find(t) ?: return null
        val expr = m.groupValues[1]
            .replace(Regex("\\bplus\\b"), "+")
            .replace(Regex("\\bminus\\b"), "-")
            .replace(Regex("\\btimes\\b|\\bmultiplied by\\b"), "*")
            .replace(Regex("\\bdivided by\\b|\\bover\\b"), "/")
        val cleaned = expr.trim().trimEnd('.', '?', '!')
        if (!Regex("^[0-9+\\-*/(). ]+$").matches(cleaned)) return null
        return try {
            val result = ExprParser(cleaned).parse()
            "That's ${format(result)}."
        } catch (e: Exception) {
            null
        }
    }

    private fun format(value: Double): String {
        return if (value == value.toLong().toDouble()) {
            value.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", value)
        }
    }

    private fun unitSeconds(unit: String): Long = when (unit.firstOrNull()) {
        'h' -> 3600L
        'm' -> 60L
        else -> 1L
    }

    private fun prettyDuration(seconds: Long): String {
        val h = seconds / 3600
        val mnt = (seconds % 3600) / 60
        val sec = seconds % 60
        val parts = mutableListOf<String>()
        if (h > 0) parts.add("$h hour${if (h > 1) "s" else ""}")
        if (mnt > 0) parts.add("$mnt minute${if (mnt > 1) "s" else ""}")
        if (sec > 0) parts.add("$sec second${if (sec > 1) "s" else ""}")
        return if (parts.isEmpty()) "0 seconds" else parts.joinToString(" and ")
    }

    private fun openContacts(): String {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return ""
    }

    private fun openAppList(): String {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return ""
    }

    private fun openWebSearch(query: String) {
        val url = "https://www.google.com/search?q=" + Uri.encode(query)
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun parseClock(hour: String, minute: String?, meridiem: String?): Pair<Int, Int> {
        var h = hour.toInt()
        val m = minute?.toIntOrNull() ?: 0
        when {
            meridiem?.startsWith("p") == true && h < 12 -> h += 12
            meridiem?.startsWith("a") == true && h == 12 -> h = 0
        }
        return Pair(h, m)
    }

    private fun scheduleAlarm(m: MatchResult): String {
        val (hour, minute) = parseClock(m.groupValues[1], m.groupValues[2], m.groupValues[3])
        return scheduleAtNext(hour, minute, "Alarm", "Wake up!", "Wake up!")
    }

    private fun scheduleReminderAt(m: MatchResult): String {
        val what = m.groupValues[1].trim()
        val (hour, minute) = parseClock(m.groupValues[2], m.groupValues[3], m.groupValues[4])
        return scheduleAtNext(hour, minute, "Reminder", what, "Reminder: $what")
    }

    private fun scheduleAtNext(
        hour: Int, minute: Int, title: String, message: String, spoken: String
    ): String {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        scheduled.add(scheduleIn(cal.timeInMillis - System.currentTimeMillis(), title, message, spoken))
        return ""
    }

    private fun scheduleIn(delayMs: Long, title: String, message: String, spoken: String): Runnable {
        val task = Runnable {
            notifyNow(title, message)
            say(spoken)
        }
        handler.postDelayed(task, delayMs)
        return task
    }

    private fun cancelScheduled() {
        timers.values.forEach { handler.removeCallbacks(it) }
        timers.clear()
        scheduled.forEach { handler.removeCallbacks(it) }
        scheduled.clear()
    }

    private fun tryConvert(t: String): String? {
        val temp = Regex(
            "(-?[0-9]+(?:\\.[0-9]+)?) ?(?:degrees? )?(celsius|fahrenheit|c|f) (?:to|in|into) (celsius|fahrenheit|c|f)\\b"
        ).find(t)
        if (temp != null) {
            val value = temp.groupValues[1].toDouble()
            val from = temp.groupValues[2].lowercase(Locale.US)
            val to = temp.groupValues[3].lowercase(Locale.US)
            val celsius = if (from.startsWith("f")) (value - 32) * 5 / 9 else value
            val result = if (to.startsWith("f")) celsius * 9 / 5 + 32 else celsius
            val name = if (to.startsWith("f")) "Fahrenheit" else "Celsius"
            return "That's ${format(result)} degrees $name."
        }
        val u = Regex("([0-9]+(?:\\.[0-9]+)?) ?([a-z/]+) (?:to|in|into) ([a-z/]+)\\b").find(t)
            ?: return null
        val value = u.groupValues[1].toDouble()
        val from = u.groupValues[2].lowercase(Locale.US)
        val to = u.groupValues[3].lowercase(Locale.US)
        val result: Double? = when {
            lengths.containsKey(from) && lengths.containsKey(to) ->
                value * lengths[from]!! / lengths[to]!!
            weights.containsKey(from) && weights.containsKey(to) ->
                value * weights[from]!! / weights[to]!!
            speeds.containsKey(from) && speeds.containsKey(to) ->
                value * speeds[from]!! / speeds[to]!!
            else -> null
        }
        return result?.let { "That's ${format(it)} $to." }
    }

    private val lengths = mapOf(
        "mm" to 0.001, "millimeter" to 0.001, "millimeters" to 0.001,
        "cm" to 0.01, "centimeter" to 0.01, "centimeters" to 0.01,
        "m" to 1.0, "meter" to 1.0, "meters" to 1.0,
        "km" to 1000.0, "kilometer" to 1000.0, "kilometers" to 1000.0,
        "ft" to 0.3048, "foot" to 0.3048, "feet" to 0.3048,
        "in" to 0.0254, "inch" to 0.0254, "inches" to 0.0254,
        "yd" to 0.9144, "yard" to 0.9144, "yards" to 0.9144,
        "mile" to 1609.344, "miles" to 1609.344
    )

    private val weights = mapOf(
        "g" to 0.001, "gram" to 0.001, "grams" to 0.001,
        "kg" to 1.0, "kilo" to 1.0, "kilos" to 1.0,
        "kilogram" to 1.0, "kilograms" to 1.0,
        "lb" to 0.453592, "lbs" to 0.453592,
        "pound" to 0.453592, "pounds" to 0.453592,
        "oz" to 0.0283495, "ounce" to 0.0283495, "ounces" to 0.0283495,
        "ton" to 1000.0, "tons" to 1000.0
    )

    private val speeds = mapOf(
        "kmh" to 1.0, "kph" to 1.0, "mph" to 1.609344, "knots" to 1.852
    )

    private fun isActionCommand(t: String): Boolean {
        return Regex(
            "^(open|launch|start|call|dial|text|set|wake me|remind|take a note|note that|" +
                "write down|play|turn|search|google|look up|learn|remember|toggle|switch|" +
                "read|delete|clear|flashlight|torch|cancel|louder|quieter|mute|take a photo)\\b"
        ).containsMatchIn(t)
    }

    private fun backgroundSearch(query: String) {
        Thread {
            val answer = try {
                WebAnswer.fetch(query)
            } catch (e: Exception) {
                null
            }
            handler.post {
                say(answer ?: "I looked everywhere but couldn't find an answer for that.")
            }
        }.start()
    }

    private fun handleArabic(raw: String): String {
        val t = normalizeArabic(raw)
        if (t.isBlank()) return ""

        val unknown = pendingLearn
        if (unknown != null && t != normalizeArabic(unknown) && isActionCommandAr(t)) {
            pendingLearn = null
            skills.put(unknown, raw.trim())
        }

        skills.recall(t)?.let { return handle(it) }

        if (t.contains(Regex("^(تاني|كرر|اعملها تاني|نفس الطلب)"))) {
            val last = lastActionCommand
            return if (last != null) handle(last) else "مفيش حاجة أكررها لحد دلوقتي."
        }
        lastActionCommand = t

        if (t.contains("انجليزي")) {
            return if ((prefs.getString("lang", "en") ?: "en") == "en") {
                "I'm already talking English."
            } else {
                onLanguageSwitch?.invoke("en")
                "Okay, English it is."
            }
        }
        if (t.contains("عربي")) {
            return "أنا كلمك عربي أصلا. تحب أعمل ايك؟"
        }
        if (t.contains(Regex("اقفل وضع الصاحب|بطل تقول كلام من نفسك"))) {
            prefs.edit().putBoolean("friend_mode", false).apply()
            return "تمام — مش هتكلم غير لما تناديني."
        }
        if (t.contains(Regex("شغل وضع الصاحب|خليك صاحبي|بقالي صاحبي"))) {
            prefs.edit().putBoolean("friend_mode", true).apply()
            return "تمام يا صاحبي، هأسأل عليك كل شوية."
        }
        if (t.contains(Regex("بطل نتكلم|خلاص كفاية|اسكت لحد ما اناديك"))) {
            prefs.edit().remove("chat_mode").apply()
            return "تمام — ناديني باسمي لما تحب."
        }
        if (t.contains(Regex("يلا نتكلم|اتكلم معايا|نتكلم مع بعض"))) {
            prefs.edit().putBoolean("chat_mode", true).apply()
            return "أنا سامعك، اتكلم براحتك. لما تخلص قول: خلاص كفاية."
        }

        if (t.contains(Regex("ازيك|عامل ايه|اهلا|سلام|هاي|هلا|صباح الخير|مساء الخير"))) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            return when {
                t.contains("صباح الخير") -> "صباح النور! عاملة ايه؟"
                t.contains("مساء الخير") -> "مساء النور! عاملة ايه؟"
                hour < 12 -> "صباح الفل! أنا تمام الحمد لله، انت عامل ايه؟"
                hour < 18 -> "نهارك سعيد! أنا تمام، انت عامل ايه؟"
                else -> "مساء الفل! أنا تمام الحمد لله، انت عامل ايه؟"
            }
        }
        if (t.contains(Regex("اسمك ايه|انت مين|مين انت"))) {
            return "أنا $assistantName، مساعدك الشخصي اللي بيشتغل على موبايلك بس."
        }
        Regex("(?:اسمك|كنيك|ناديك) (.+)").find(t)?.let {
            val name = it.groupValues[1].trim()
            prefs.edit().putString("name", name).apply()
            return "تحت أمرك يا $name."
        }
        if (t.contains(Regex("شكرا|متشكر|تسلم"))) {
            return "العفو، دايما في خدمتك."
        }
        if (t.contains(Regex("تصبح على|تصبح علي"))) {
            return "تصبح علي خير! أنا هفضل صاحي على الموبايل."
        }
        if (t.contains("زهقت") || t.contains("ممل")) {
            return "تحب نكتة، معلومة، موسيقي — ولا نتكلم بس؟"
        }
        if (t.contains("زعلان") || t.contains("مكسور") || t.contains("مش قادر")) {
            return "أنا معاك. تحب نكتة ترفعك، موسيقي، ولا نتكلم؟"
        }
        if (t.contains("بحبك")) {
            return "وأنا معاك دايما."
        }
        if (t.contains(Regex("انت احسن|جامد|شغل عالي|برافو"))) {
            return "ده واجبي!"
        }
        if (t.contains(Regex("اخبارك|اي الاخبار|إيه الأخبار"))) {
            return "كله تمام الحمد لله. انت عامل ايه؟"
        }

        if (t.contains(Regex("بتعمل ايه|تعرف تعمل ايه|قدراتك|ايه اللي تعرف تعمله"))) {
            return "أنا أعمل كل حاجة: أصحيك في الوقت، أفكرك بأي حاجة، أتكلم مع أي حد، أبعت رسايل، أفتح أي برنامج، أتحكم في الإضاءة والصوت والأغاني، " +
                "أنور الكشاف، أصور، أشغل أغاني، أظبط الصوت، أحسب، أحول وحدات، أجاوب على أي سؤال، " +
                "وأتعلم أي حاجة جديدة انت تعلمني إياها. قول: اتعلم ان كذا يعني كذا."
        }
        if (t.contains(Regex("كام مهارة|مهاراتك"))) {
            return "أنا حافظ ${skills.count()} مهارة انت علمني إياها."
        }
        if (t.contains(Regex("الساعة كام|ساعة كام|الوقت كام|كام الساعة"))) {
            return "الساعة دلوقتي ${SimpleDateFormat("h:mm a", Locale.US).format(Date())}."
        }
        if (t.contains(Regex("النهارده كام|التاريخ|النهارده ايه|كام اليوم|انهرده كام"))) {
            return "النهارده ${SimpleDateFormat("EEEE، MMMM d", Locale("ar")).format(Date())}."
        }
        if (t.contains(Regex("البطاريه|الشحن كام|البطار\\S*"))) {
            return arBattery()
        }
        Regex("(?:حط|ضبط|اظبط) (?:تايمر|استوب واتش)? ?(?:ل)? ?(\\d+) ?(دقيقة|دقايق|ثانية|ثواني|ساعة|ساعات)")
            .find(t)?.let {
                var seconds = it.groupValues[1].toLong() * unitSeconds(it.groupValues[2])
                val label = "timer-${System.nanoTime()}"
                val task = Runnable {
                    timers.remove(label)
                    notifyNow("Timer", "خلص الوقت!")
                    say("خلص الوقت!")
                }
                timers[label] = task
                handler.postDelayed(task, seconds * 1000L)
                return ""
            }
        Regex("(?:صحيني|حط منبه|ضبط منبه|ظبط منبه)(?: الساعة)? (\\d{1,2})(?::(\\d{2}))? ?(ص|م|صباحا|مساء)?(?!\\s*(?:دقيقة|دقايق|ثانية|ثواني|ساعة|ساعات))")
            .find(t)?.let {
                val (h, mn) = parseClockAr(it.groupValues[1], it.groupValues[2], it.groupValues[3])
                return scheduleAtNext(h, mn, "منبه", "قوم يا نايم!", "المنبه! قوم.")
            }
        Regex("فكرني (?:ب)?(.+?) (?:الساعة|في الساعة) (\\d{1,2})(?::(\\d{2}))? ?(ص|م|صباحا|مساء)?")
            .find(t)?.let {
                val what = it.groupValues[1].trim()
                val cal = parseClockAr(it.groupValues[2], it.groupValues[3], it.groupValues[4])
                return scheduleAtNext(cal.first, cal.second, "فكرني", what, "فكرتك: $what")
            }
        Regex("فكرني (?:ب)?(.+?) بعد (\\d+) (دقيقة|دقايق|ثانية|ثواني|ساعة|ساعات)")
            .find(t)?.let {
                val what = it.groupValues[1].trim()
                val seconds = it.groupValues[2].toLong() * unitSeconds(it.groupValues[3])
                val task = Runnable {
                    notifyNow("فكرني", what)
                    say("فكرتك: $what")
                }
                handler.postDelayed(task, seconds * 1000L)
                return ""
            }
        if (t.contains("انسى")) {
            val what = t.replace(Regex("انسى (?:ان )?"), "").trim()
            skills.remove(what)
            memory.forget(what)
            return ""
        }
        Regex("اتعلم ان (.+?) يعني (.+)").find(t)?.let {
            skills.put(it.groupValues[1], it.groupValues[2])
            return handle(it.groupValues[2])
        }
        Regex("(?:افتكر|فكر) ان (.+?) (?:هو|هي) (.+)").find(t)?.let {
            memory.put(it.groupValues[1], it.groupValues[2])
            return ""
        }
        if (t.contains(Regex("الملاحظات|ملاحظاتي"))) {
            val all = notes.read()
            return if (all.isEmpty()) {
                "مفيش ملاحظات لحد دلوقتي."
            } else {
                "آخر ملاحظاتك: " + all.takeLast(3).joinToString("؛ ")
            }
        }
        Regex("(?:اكتب ملاحظة|سجل ان) (.+)").find(t)?.let {
            notes.add(it.groupValues[1])
            return ""
        }
        if (t.contains(Regex("نكتة|ضحكني|هزر|قول نكتة"))) {
            return arJokes[Random.nextInt(arJokes.size)]
        }
        if (t.contains(Regex("معلومة|حكاية حلوة|قول حاجة"))) {
            return arFacts[Random.nextInt(arFacts.size)]
        }
        if (t.contains(Regex("الطقس|الجو"))) {
            backgroundSearch(raw.trim())
            return ""
        }
        if (t.contains(Regex("اقفل الاغنيه|وقفي الاغاني|واقف الاغاني|اقفل الموسيقى|وقفي الموسيقى|شغل واقف الاغاني"))) {
            return mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        if (t.contains(Regex("اللي بعدها|اللي بعده|شغل اللي بعدها|التاليه"))) {
            return mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        if (t.contains(Regex("اللي قبلها|اللي فاتت|اللي قبل كده"))) {
            return mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        if (t.contains("الواي فاي") || t.contains("واي فاي")) {
            return showPanel(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_WIFI_SETTINGS)
        }
        if (t.contains("بلوتوث")) {
            return openSettings(Settings.ACTION_BLUETOOTH_SETTINGS)
        }
        if (t.contains(Regex("وضع التوفير|توفير الطاقه|توفير الطاقة"))) {
            return openSettings(Settings.ACTION_BATTERY_SAVER_SETTINGS)
        }
        if (t.contains(Regex("السطوع اعلي|زود السطوع|زود الاضاءه|اعلي الاضاءه"))) {
            return adjustBrightness(40)
        }
        if (t.contains(Regex("السطوع اقل|قلل السطوع|قلل الاضاءه|واطي الاضاءه"))) {
            return adjustBrightness(-40)
        }
        if (t.contains("اعدادات الشاشه")) {
            return openSettings(Settings.ACTION_DISPLAY_SETTINGS)
        }
        if (t.contains(Regex("اعدادات التخزين|مساحة التخزين"))) {
            return openSettings(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
        }
        if (t.contains(Regex("اعدادات التاريخ|التاريخ والوقت"))) {
            return openSettings(Settings.ACTION_DATE_SETTINGS)
        }
        if (t.contains("صوت المنبه")) {
            return adjustVolume(
                if (t.contains(Regex("اقل|واطي|وطي|نزل"))) "down" else "up",
                AudioManager.STREAM_ALARM
            )
        }
        if (t.contains("صوت الرنين")) {
            return adjustVolume(
                if (t.contains(Regex("اقل|واطي|وطي|نزل"))) "down" else "up",
                AudioManager.STREAM_RING
            )
        }
        Regex("(?:امسح|احذف|شيل) (?:تطبيق )?(.+)").find(t)?.let {
            return uninstallApp(it.groupValues[1])
        }

        Regex("(?:^| )(?:افتح|شغل) (.+)").find(t)?.let { return openApp(it.groupValues[1]) }
        if (t.contains(Regex("رد على الاتصال|اقبل الاتصال|رد عليه|ارده"))) {
            return answerCall()
        }
        if (t.contains(Regex("ارفض|اقطع الاتصال|منع الاتصال"))) {
            return endCall()
        }
        Regex("(?:^| )(?:اتصل ب|اتصل|كلم) (.+)").find(t)?.let { return startCall(it.groupValues[1].trim()) }
        Regex("(?:ابعت|بعت) واتساب (?:لـ|ل)?(.+?) (?:يقول|ان) (.+)").find(t)?.let {
            return whatsappMessage(it.groupValues[1].trim(), it.groupValues[2].trim())
        }
        Regex("(?:ابعت|بعت) واتساب (?:لـ|ل)(.+)").find(t)?.let {
            return whatsappMessage(it.groupValues[1].trim(), "")
        }
        Regex("(?:شغل|دور) (.+?) (?:علي يوتيوب|على يوتيوب|في يوتيوب)").find(t)?.let {
            return searchInApp(
                it.groupValues[1], "com.google.android.youtube",
                "https://www.youtube.com/results?search_query="
            )
        }
        Regex("(?:شغل|دور) (.+?) (?:علي سبوتيفاي|على سبوتيفاي|في سبوتيفاي)").find(t)?.let {
            return spotifySearch(it.groupValues[1])
        }
        Regex("انشر (.+?) (?:علي فيسبوك|على فيسبوك|في فيسبوك)").find(t)?.let {
            return shareTo(it.groupValues[1].trim(), "com.facebook.katana")
        }
        Regex("انشر (.+?) (?:علي انستجرام|على انستجرام|في انستجرام)").find(t)?.let {
            return shareTo(it.groupValues[1].trim(), "com.instagram.android")
        }
        Regex("(?:وديني|امشي|اعمل اتجاه|اتجه) (?:لـ|لى|ل|إلي)?(.+)").find(t)?.let {
            return navigateTo(it.groupValues[1].trim())
        }
        Regex("(?:ابعت|بعت) (?:رسالة ل)?(.+?) (?:يقول|ان) (.+)").find(t)?.let {
            return textMessage(it.groupValues[1].trim(), it.groupValues[2].trim())
        }
        Regex("(?:دور علي|دور على|ابحث عن|دور|ابحث) (.+)").find(t)?.let {
            backgroundSearch(it.groupValues[1].trim())
            return ""
        }
        if (t.contains("اطفي النور")) return toggleTorch(false)
        if (t.contains(Regex("ولع النور|شعل النور|الفانل|الكشاف"))) return toggleTorch(null)
        if (t.contains(Regex("اعلي صوت|صوت اعلي|علل الصوت|زود الصوت"))) return adjustVolumeAr("up")
        if (t.contains(Regex("قلل الصوت|صوت اقل|واطي الصوت|وطي الصوت"))) return adjustVolumeAr("down")
        if (t.contains(Regex("اسكت الصوت|سكت الصوت|اطفي الصوت"))) return adjustVolumeAr("mute")
        if (t.contains(Regex("شغل موسيقي|شغل اغاني|حط موسيقي|شغل مزيكة"))) {
            return openCategory(Intent.CATEGORY_APP_MUSIC, "music")
        }
        if (t.contains(Regex("صور|افتح الكاميرا|الكاميرا"))) {
            return openAction("android.media.action.STILL_IMAGE_CAMERA", "camera")
        }
        if (t.contains(Regex("\\d"))) {
            val expr = t.replace("زائد", "+").replace("ناقص", "-")
                .replace(Regex(" في |×"), "*").replace(Regex("قسمة| علي "), "/")
            tryMath("calculate " + expr)?.let { return it }
            tryConvert(expr)?.let { return it }
        }
        if (Regex("^(?:مين|ايه|ليه|ازاي|فين|امتى|هل|كيف|ليه |من قال|هو ايه)")
                .containsMatchIn(t.trim())
        ) {
            backgroundSearch(raw.trim())
            return ""
        }
        pendingLearn = t
        return arClarifications[Random.nextInt(arClarifications.size)]
    }

    private val arClarifications = listOf(
        "تحب أضبط منبه، أفكرك بحاجة، ولا أفتح برنامج؟",
        "ممكن توضحلي: منبه، فكرني، ولا ملاحظة؟",
        "قولي أكتر: أظبطلك حاجة ولا أفتحلك حاجة؟"
    )

    private val arJokes = listOf(
        "مرة واحد حط منبه الساعة خمس الصبح عشان يقوم بدري، المنبه قام هو نام.",
        "سألوا واحد: لو عندك عشر جنيهات واخوك طلب منك خمسة، كام هيفضل معاك؟ قال: عشرة، أخويا عمره ما هيديني.",
        "اتنين مشيوا في الصحرا، واحد قال: إحنا ضايعين؟ قال الآخر: لأ، إحنا واصلين بس مش عارفين لفين.",
        "مرة واحد اشترى ببغاء غالي عشان يتكلم، بعد أسبوع سألوه: بيتكلم؟ قال: لأ، بس الندم عليا بيتكلم.",
        "سألوا واحد: إيه رأيك في الزحمة؟ قال: أحلى حاجة فيها إني بقى عندي وقت أسمع الراديو وأنا واقف."
    )

    private val arFacts = listOf(
        "قلب الجمبري بيضرب في راسه.",
        "العسل عمره ما بيبوظ، لقوا عسل عمره تلات آلاف سنة لسه كويس.",
        "الأخطبوط عنده تلات قلوب.",
        "الموبايل اللي في إيدك ده أقوى من الكمبيوتر اللي وصّل الإنسان القمر.",
        "القروش كانت موجودة على الأرض قبل الشجر.",
        "اليوم على كوكب فينوس أطول من السنة كلها عليه."
    )

    private fun adjustVolumeAr(direction: String): String {
        val reply = adjustVolume(direction)
        return reply
    }

    private fun arBattery(): String {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val charging = intent?.getIntExtra(
            BatteryManager.EXTRA_STATUS, -1
        ) == BatteryManager.BATTERY_STATUS_CHARGING
        return if (charging) {
            "البطارية $pct في المية وعلي الشحن الحين."
        } else {
            "البطارية $pct في المية."
        }
    }

    private fun parseClockAr(hour: String, minute: String, meridiem: String): Pair<Int, Int> {
        var h = hour.toInt()
        val mn = minute.toIntOrNull() ?: 0
        val mer = meridiem
        when {
            mer == "م" && h < 12 -> h += 12
            (mer == "ص" || mer == "صباحا") && h == 12 -> h = 0
        }
        return Pair(h, mn)
    }

    private fun normalizeArabic(s: String): String {
        val sb = StringBuilder()
        for (c in s.lowercase(Locale.US)) {
            when {
                c in '\u064B'..'\u0652' || c == '\u0640' -> Unit
                c == 'أ' || c == 'إ' || c == 'آ' -> sb.append('ا')
                c == 'ى' -> sb.append('ي')
                c == 'ة' -> sb.append('ه')
                c in '\u0660'..'\u0669' -> sb.append('0' + (c - '\u0660'))
                c in '\u06F0'..'\u06F9' -> sb.append('0' + (c - '\u06F0'))
                else -> sb.append(c)
            }
        }
        return sb.toString().trim()
    }

    private fun isActionCommandAr(t: String): Boolean {
        return Regex("^(افتح|شغل|كلم|اتصل|ابعت|بعت|ضبط|حط|ظبط|فكرني|ولع|اطفي|اكتب|سجل|دور|ابحث|اتعلم|انسى|صور|صوت)")
            .containsMatchIn(t.trim())
    }

    private fun adjustBrightness(delta: Int): String {
        if (!Settings.System.canWrite(context)) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return "Allow me to modify system settings once, and I'll handle brightness from now on."
        }
        return try {
            val cur = Settings.System.getInt(
                context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128
            )
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                (cur + delta).coerceIn(10, 255)
            )
            ""
        } catch (e: Exception) {
            "I couldn't change the brightness."
        }
    }

    private fun setBrightness(value: Int): String {
        if (!Settings.System.canWrite(context)) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return "Allow me to modify system settings once, and I'll handle brightness from now on."
        }
        return try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                value.coerceIn(10, 255)
            )
            ""
        } catch (e: Exception) {
            "I couldn't change the brightness."
        }
    }

    private fun uninstallApp(query: String): String {
        val pkg = findAppPackage(query)
            ?: return "I couldn't find an app called $query."
        context.startActivity(
            Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return ""
    }

    private fun whatsappMessage(to: String, body: String): String {
        val digits = to.replace(Regex("[^0-9+]"), "")
        val number = if (digits.length >= 8) {
            digits.replace("+", "")
        } else {
            findContactNumber(to)?.replace(Regex("[^0-9]"), "") ?: return openContacts()
        }
        var url = "https://wa.me/$number"
        if (body.isNotBlank()) {
            url += "?text=" + Uri.encode(body)
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            ""
        } else {
            openAppList()
        }
    }

    private fun searchInApp(query: String, pkg: String, urlTemplate: String): String {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(urlTemplate + Uri.encode(query))
        ).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            ""
        } catch (e: Exception) {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
            }
            ""
        }
    }

    private fun spotifySearch(query: String): String {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(query)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            ""
        } catch (e: Exception) {
            val launch = context.packageManager.getLaunchIntentForPackage("com.spotify.music")
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
            }
            ""
        }
    }

    private fun shareTo(text: String, pkg: String): String {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
            .setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            ""
        } catch (e: Exception) {
            openAppList()
        }
    }

    private fun navigateTo(place: String): String {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("google.navigation:q=" + Uri.encode(place))
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            ""
        } else {
            openAppList()
        }
    }

    private fun friendSay() {
        if (!prefs.getBoolean("friend_mode", true)) return
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (hour < 9 || hour >= 23) return
        if (Random.nextInt(100) >= 35) return
        val ar = (prefs.getString("lang", "en") ?: "en") == "ar"
        val lines = if (ar) arFriendLines else friendLines
        say(lines[Random.nextInt(lines.size)])
    }

    private val friendLines = listOf(
        "Just checking on you — everything's running smooth.",
        "Remember to drink some water.",
        "If you need anything, you know I'm here.",
        "Miss me? Just say hey.",
        "Quick tip: say 'learn that X means Y' and I'll do it forever."
    )

    private val arFriendLines = listOf(
        "بس بأسأل عليك، كله تمام؟",
        "فاكرب تشرب مية.",
        "لو محتاج أي حاجة، أنا هنا.",
        "وحشتني، قول هي موبايل.",
        "نصيحة: قول اتعلم ان كذا يعني كذا وأعملها ليك دايما."
    )

    companion object {
        private const val ALERTS_CHANNEL = "alerts"
        private const val OPTIMIZE_INTERVAL_MS = 30 * 60_000L
        private const val FRIEND_INTERVAL_MS = 45 * 60_000L
        private const val CACHE_TTL_MS = 10 * 60_000L

        private val jokes = listOf(
            "Why don't scientists trust atoms? Because they make up everything!",
            "What do you call a fake noodle? An impasta!",
            "Why did the phone go to therapy? It lost all its contacts!",
            "Why do programmers prefer dark mode? Because light attracts bugs!",
            "What did the ocean say to the beach? Nothing, it just waved.",
            "Why did the scarecrow win an award? He was outstanding in his field.",
            "What do you call cheese that isn't yours? Nacho cheese!",
            "Why can't your nose be 12 inches long? Because then it would be a foot!",
            "What has ears but can't hear? A cornfield!",
            "I told my phone a joke about airplanes. It went right over its head."
        )

        private val facts = listOf(
            "Honey never spoils. Archaeologists found 3000 year old honey that was still good to eat.",
            "An octopus has three hearts.",
            "A day on Venus is longer than its year.",
            "Bananas are berries, but strawberries are not.",
            "Your phone has more computing power than the computers that sent humans to the Moon.",
            "Sharks existed on Earth before trees did.",
            "The Eiffel Tower grows about 15 centimeters taller in summer heat.",
            "There are more possible chess games than atoms in the observable universe.",
            "Hot water can freeze faster than cold water. It's called the Mpemba effect.",
            "A bolt of lightning is about five times hotter than the surface of the Sun."
        )
    }
}

class ExprParser(private val s: String) {
    private var i = 0

    fun parse(): Double {
        val v = expr()
        skip()
        if (i < s.length) throw IllegalArgumentException("Unexpected character at $i")
        return v
    }

    private fun expr(): Double {
        var v = term()
        while (true) {
            skip()
            if (i < s.length && (s[i] == '+' || s[i] == '-')) {
                val op = s[i++]
                val r = term()
                v = if (op == '+') v + r else v - r
            } else {
                return v
            }
        }
    }

    private fun term(): Double {
        var v = factor()
        while (true) {
            skip()
            if (i < s.length && (s[i] == '*' || s[i] == '/')) {
                val op = s[i++]
                val r = factor()
                v = if (op == '*') v * r else v / r
            } else {
                return v
            }
        }
    }

    private fun factor(): Double {
        skip()
        if (i < s.length && s[i] == '(') {
            i++
            val v = expr()
            skip()
            if (i < s.length && s[i] == ')') i++
            return v
        }
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
        if (start == i) throw IllegalArgumentException("Number expected at $i")
        return s.substring(start, i).toDouble()
    }

    private fun skip() {
        while (i < s.length && s[i] == ' ') i++
    }
}
