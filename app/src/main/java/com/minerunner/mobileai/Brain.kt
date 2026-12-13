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
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Brain(
    private val context: Context,
    private val handler: Handler,
    private val say: (String) -> Unit
) {
    private val memory = MemoryStore(context)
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

        if (t.contains(Regex("hello|hi there|good morning|good evening|good afternoon"))) {
            return "Hello! I'm listening."
        }
        Regex("(?:your name is|call you|i'?ll call you) (.+)")
            .find(t)?.let {
                val name = it.groupValues[1].trim()
                    .split(" ").joinToString(" ") { w ->
                        w.replaceFirstChar { c -> c.uppercase() }
                    }
                context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .edit().putString("name", name).apply()
                return "Okay, you can call me $name from now on. " +
                    "I'll answer to \"hey ${name.lowercase()}\"."
            }

        if (t.contains("who are you") || t.contains("your name")) {
            return "I'm $assistantName, your offline assistant."
        }
        if (t.contains("thank you")) {
            return "You're welcome."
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
                return "Okay, I'll remember that."
            }

        Regex("(?:what(?:'s| is| was)|when is|do you remember) (?:my |the )?(.+)")
            .find(t)?.let {
                memory.recall(it.groupValues[1])?.let { v -> return "$v." }
            }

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

        val examples = "I can tell the time or date, set timers, give reminders, " +
            "remember things you tell me, open apps, use the flashlight, " +
            "report the battery, and do math."
        return "I heard: ${raw.trim()}. $examples"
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
        return "Timer set for ${prettyDuration(seconds)}."
    }

    private fun cancelTimers(): String {
        if (timers.isEmpty()) return "There are no timers running."
        timers.values.forEach { handler.removeCallbacks(it) }
        timers.clear()
        return "Timers cancelled."
    }

    private fun scheduleReminder(m: MatchResult): String {
        val seconds = m.groupValues[2].toLong() * unitSeconds(m.groupValues[3])
        val what = m.groupValues[1].trim()
        val task = Runnable {
            notifyNow("Reminder", what)
            say("Reminder: $what")
        }
        handler.postDelayed(task, seconds * 1000L)
        return "I'll remind you to $what in ${prettyDuration(seconds)}."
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
        return "$title noted."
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
            "Opening ${match.loadLabel(pm)}."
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
            "Calling $label."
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
            if (torchOn) "Flashlight on." else "Flashlight off."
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
