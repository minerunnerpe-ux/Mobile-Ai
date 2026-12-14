package com.minerunner.mobileai

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object WebAnswer {

    fun fetch(query: String): String? {
        return try {
            duck(query) ?: wiki(query)
        } catch (e: Exception) {
            null
        }
    }

    private fun duck(query: String): String? {
        return try {
            val url = URL(
                "https://api.duckduckgo.com/?q=" + URLEncoder.encode(query, "UTF-8") +
                    "&format=json&no_html=1&skip_disambig=1"
            )
            val json = JSONObject(get(url))
            for (key in listOf("AbstractText", "Answer", "Definition")) {
                val value = json.optString(key).trim()
                if (value.isNotEmpty() && value != "null") return value
            }
            related(json)
        } catch (e: Exception) {
            null
        }
    }

    private fun related(json: JSONObject): String? {
        return try {
            val topics = json.optJSONArray("RelatedTopics") ?: return null
            for (i in 0 until topics.length()) {
                val text = topics.getJSONObject(i).optString("Text").trim()
                if (text.isNotEmpty()) return text
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    private fun wiki(query: String): String? {
        return try {
            val title = URLEncoder.encode(query.trim().replace(' ', '_'), "UTF-8")
            val wikiLang = if (query.any { it in '\u0600'..'\u06FF' }) "ar" else "en"
            val body = get(URL("https://$wikiLang.wikipedia.org/api/rest_v1/page/summary/$title"))
            JSONObject(body).optString("extract").trim().takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }

    private fun get(url: URL): String {
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 6000
        conn.setRequestProperty("User-Agent", "MobileAI/1.0 (offline assistant)")
        try {
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
