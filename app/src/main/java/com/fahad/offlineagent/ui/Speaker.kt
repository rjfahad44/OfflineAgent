package com.fahad.offlineagent.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Reads replies aloud with the platform text-to-speech engine. Purely optional
 * and fully on-device; the UI only enables it when the user turns it on.
 */
class Speaker(context: Context) {

    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) runCatching { tts?.language = Locale.getDefault() }
            }
        }
    }

    fun speak(text: String) {
        if (!ready || text.isBlank()) return
        val clean = text
            .replace(Regex("[`*#_>]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(700)
        if (clean.isEmpty()) return
        runCatching { tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "reply") }
    }

    fun stop() {
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }
}
