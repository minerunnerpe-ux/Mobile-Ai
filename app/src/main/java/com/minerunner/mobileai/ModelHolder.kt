package com.minerunner.mobileai

import android.content.Context
import org.vosk.Model
import org.vosk.android.StorageService
import java.io.File
import java.io.IOException

object ModelHolder {
    @Volatile
    var model: Model? = null

    @Volatile
    var lang: String = "en"

    @Volatile
    private var unpacking = false

    @Synchronized
    fun unpack(context: Context, lang: String, onReady: (Model) -> Unit, onError: (String) -> Unit) {
        if (this.lang == lang) {
            model?.let { onReady(it); return }
        }
        if (unpacking) {
            onError("still-preparing")
            return
        }
        unpacking = true
        val asset = if (lang == "ar") "model-small-ar-0.3" else "model-small-en-us-0.15"
        val dir = if (lang == "ar") "model-ar" else "model"
        File(context.filesDir, dir).deleteRecursively()
        StorageService.unpack(
            context, asset, dir,
            { m: Model ->
                model = m
                this.lang = lang
                unpacking = false
                onReady(m)
            },
            { e: IOException ->
                unpacking = false
                onError(e.message ?: "unknown error")
            })
    }

    @Synchronized
    fun closeActive() {
        try {
            model?.close()
        } catch (e: Exception) {
        }
        model = null
    }
}
