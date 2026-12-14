package com.minerunner.mobileai

import android.content.Context
import org.json.JSONObject
import java.io.File

class MemoryStore(context: Context) {
    private val file = File(context.filesDir, "memory.json")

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

    fun put(key: String, value: String) {
        val obj = load()
        obj.put(key.trim().lowercase(), value.trim())
        file.writeText(obj.toString(2))
    }

    fun recall(query: String): String? {
        val obj = load()
        val q = query.trim().lowercase()
        val keys = ArrayList<String>()
        obj.keys().forEachRemaining(keys::add)
        for (key in keys) {
            if (q.contains(key) || key.contains(q)) return obj.getString(key)
        }
        return null
    }

    fun forget(query: String): Boolean {
        val obj = load()
        val q = query.trim().lowercase()
        val keys = ArrayList<String>()
        obj.keys().forEachRemaining(keys::add)
        val hit = keys.firstOrNull { q.contains(it) || it.contains(q) } ?: return false
        obj.remove(hit)
        file.writeText(obj.toString(2))
        return true
    }
}

class NotesStore(context: Context) {
    private val file = File(context.filesDir, "notes.txt")

    fun add(line: String) {
        file.appendText(line.trim() + "\n")
    }

    fun read(): List<String> {
        if (!file.exists()) return emptyList()
        return file.readLines().filter { it.isNotBlank() }
    }

    fun clear(): Int {
        val count = read().size
        file.delete()
        return count
    }
}
