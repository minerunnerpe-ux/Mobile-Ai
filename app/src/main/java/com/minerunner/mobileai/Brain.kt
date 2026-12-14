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
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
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
    private val timers = mutableMapOf<String, Runnable>()

    init {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(ALERTS_CHANNEL, "Timers and reminders", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    fun handle(raw: String): String {
        val t = raw.trim().lowercase(Locale.US)
        if (t.isBlank()) return ""

        if (t.contains(Regex("\\b(hello|hi there|hi |hey |good morning|good afternoon|good evening)"))) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val part = when {
                hour < 12 -> "Good morning"
                hour < 18 -> "Good afternoon"
                else -> "Good evening"
            }
            return "$part! $assistantName here. What do you need?"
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
        if (t.contains(Regex("what can you do|^help\\b"))) {
            return "I can tell time and date, call people, set timers and reminders, " +
                "remember facts, take notes, open apps, use the flashlight, " +
                "report the battery, do math, flip coins, roll dice, " +
                "tell jokes and share fun facts."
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
        if (t.contains(Regex("what.*time|time is it"))) {
            return "It's ${SimpleDateFormat("h:mm a", Locale.US).format(Date())}."
        }
        if (t.contains(Regex("what.*date|today.s date|what day"))) {
            return "Today is ${SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date())}."
        }
        if (t.contains("battery")) {
            return battery()
        }

        Regex("set (a )?timer for (\\d+) (second|minute|hour)s?( (and|\\+) (\\d+) (second|minute|hour)s?)?")
            .find(t)?.let { return setTimer(it) }

        if (t.startsWith("cancel") && t.contains("timer")) {
            return cancelTimers()
        }

        Regex("remind me (?:to |about |that )?(.+?) (?:in|after) (\\d+) (second|minute|hour)s?")
            .find(t)?.let { return scheduleReminder(it) }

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

        Regex("(?:turn |make it )?(?:the )?volume (up|down)")
            .find(t)?.let { return adjustVolume(it.groupValues[1]) }
        if (t.contains(Regex("\\bmute\\b"))) {
            return adjustVolume("mute")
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
        Regex("\\btext (?:message to )?(.+?)(?: saying| that | about |,|:) (.+)")
            .find(t)?.let { return textMessage(it.groupValues[1].trim(), it.groupValues[2].trim()) }

        Regex("open (.+)").find(t)?.let { return openApp(it.groupValues[1]) }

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

        tryMath(t)?.let { return it }

        return fallbacks[Random.nextInt(fallbacks.size)]
    }

    private val fallbacks = listOf(
        "Sorry, I can't do that yet.",
        "I don't know how to do that one.",
        "That's still beyond me for now."
    )

    private fun adjustVolume(direction: String): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (direction) {
            "up" -> audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "down" -> audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            else -> audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
        }
        return ""
    }

    private fun openCategory(category: String, label: String): String {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(category)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            ""
        } else {
            "I couldn't find a $label app on this phone."
        }
    }

    private fun openAction(action: String, label: String): String {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            ""
        } else {
            "I couldn't find a $label app on this phone."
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
            findContactNumber(to) ?: return "I couldn't find $to in your contacts."
        }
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

    private fun openApp(query: String): String {
        val pm = context.packageManager
        val activities = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        )
        val wanted = query.trim()
        val match = activities.firstOrNull {
            it.loadLabel(pm).toString().lowercase(Locale.US).contains(wanted)
        }
        if (match == null) {
            return "I couldn't find an app called $wanted."
        }
        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
        return if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            ""
        } else {
            "I couldn't launch that app."
        }
    }

    private fun startCall(target: String): String {
        val digits = target.replace(Regex("[^0-9+]"), "")
        if (digits.length >= 3 && digits.filter { it.isDigit() || it == '+' } == digits) {
            return placeCall(digits, digits)
        }
        val number = findContactNumber(target)
            ?: return "I couldn't find $target in your contacts."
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
        val wanted = name.lowercase(Locale.US).trim()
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
            var fallback: String? = null
            while (cursor.moveToNext()) {
                val displayName = cursor.getString(nameIdx) ?: continue
                val dn = displayName.lowercase(Locale.US)
                if (dn == wanted) return cursor.getString(numIdx)
                if (fallback == null && (dn.contains(wanted) || wanted.contains(dn))) {
                    fallback = cursor.getString(numIdx)
                }
            }
            return fallback
        }
        return null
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

    companion object {
        private const val ALERTS_CHANNEL = "alerts"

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
