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
    private var unpacking = false

    @Synchronized
    fun unpack(context: Context, onReady: (Model) -> Unit, onError: (String) -> Unit) {
        model?.let { onReady(it); return }
        if (unpacking) {
            onError("still-preparing")
            return
        }
        unpacking = true
        File(context.filesDir, "model").deleteRecursively()
        StorageService.unpack(
            context, "model-small-en-us-0.15", "model",
            { m: Model ->
                model = m
                unpacking = false
                onReady(m)
            },
            { e: IOException ->
                unpacking = false
                onError(e.message ?: "unknown error")
            })
    }
}
