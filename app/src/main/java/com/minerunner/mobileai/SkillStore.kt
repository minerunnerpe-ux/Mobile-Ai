package com.minerunner.mobileai

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.Locale

class SkillStore(context: Context) {
    private val file = File(context.filesDir, "skills.json")

    private fun load(): JSONObject {
        return if (file.exists()) {
            try {
                JSONObject(file.readText())
            } catch (e: Exception) {
                JSONObject()
            }
        } else {
            JSONObject()
        }
    }

    fun put(phrase: String, action: String) {
        val key = normalize(phrase)
        if (key.isBlank()) return
        val obj = load()
        obj.put(key, action.trim())
        file.writeText(obj.toString(2))
    }

    fun remove(phrase: String): Boolean {
        val obj = load()
        val key = normalize(phrase)
        if (!obj.has(key)) return false
        obj.remove(key)
        file.writeText(obj.toString(2))
        return true
    }

    fun count(): Int = load().length()

    fun recall(phrase: String): String? {
        val obj = load()
        if (obj.length() == 0) return null
        val q = normalize(phrase)
        if (q.isBlank()) return null
        val keys = ArrayList<String>()
        obj.keys().forEachRemaining(keys::add)
        if (obj.has(q)) return guarded(obj, q, q)
        for (key in keys) {
            if (key.length >= 4 && (key.contains(q) || q.contains(key))) {
                return guarded(obj, key, q)
            }
        }
        var bestKey: String? = null
        var bestScore = Int.MAX_VALUE
        for (key in keys) {
            val d = Text.levenshtein(q, key)
            val allowed = maxOf(2, minOf(q.length, key.length) / 3)
            if (d <= allowed && d < bestScore) {
                bestScore = d
                bestKey = key
            }
        }
        return bestKey?.let { guarded(obj, it, q) }
    }

    private fun guarded(obj: JSONObject, key: String, query: String): String? {
        val action = obj.optString(key)
        return if (action.isNotBlank() && normalize(action) != query) action else null
    }

    private fun normalize(s: String): String {
        return s.trim().lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\u0600-\\u06FF ]"), " ")
            .replace(Regex(" +"), " ")
            .trim()
    }
}

internal object Text {
    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }

    fun soundex(s: String): String {
        val first = s.firstOrNull { it.isLetter() } ?: return ""
        val codes = mapOf(
            'b' to '1', 'f' to '1', 'p' to '1', 'v' to '1',
            'c' to '2', 'g' to '2', 'j' to '2', 'k' to '2', 'q' to '2',
            's' to '2', 'x' to '2', 'z' to '2',
            'd' to '3', 't' to '3', 'l' to '4', 'm' to '5', 'n' to '5', 'r' to '6'
        )
        val sb = StringBuilder().append(first.uppercaseChar())
        var last = codes[first] ?: ' '
        for (c in s.drop(1)) {
            val code = codes[c] ?: ' '
            if (code != ' ' && code != last) sb.append(code)
            last = code
            if (sb.length == 4) break
        }
        while (sb.length < 4) sb.append('0')
        return sb.toString()
    }
}
