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
}
