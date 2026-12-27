package com.fahad.offlineagent.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Reads replies aloud with the platform text-to-speech engine. Purely optional
 * and fully on-device.
 *
 * TTS initialisation is asynchronous, so a request made before the engine is
 * ready is queued and spoken as soon as it becomes ready instead of being
 * silently dropped. [onSpeakingChanged] reports which utterance id is currently
 * being read so the chat UI can show a per-message Stop/Read button.
 */
class Speaker(
    context: Context,
    private val onSpeakingChanged: (String?) -> Unit = {},
) {

    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    @Volatile
    private var failed = false

    private val lock = Any()
    private var pending: Pair<String, String>? = null
    private val current = AtomicReference<String?>(null)

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                val ok = status == TextToSpeech.SUCCESS
                synchronized(lock) {
                    ready = ok
                    failed = !ok
                    if (ok) {
                        runCatching { tts?.language = Locale.getDefault() }
                        val queued = pending
                        pending = null
                        if (queued != null) {
                            startSpeaking(queued.first, queued.second)
                        } else {
                            onSpeakingChanged(null)
                        }
                    } else {
                        pending = null
                        current.set(null)
                        onSpeakingChanged(null)
                    }
                }
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (utteranceId != null && current.get() == utteranceId) onSpeakingChanged(utteranceId)
                }

                override fun onDone(utteranceId: String?) {
                    if (utteranceId != null && current.compareAndSet(utteranceId, null)) {
                        onSpeakingChanged(null)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId != null && current.compareAndSet(utteranceId, null)) {
                        onSpeakingChanged(null)
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId != null && current.compareAndSet(utteranceId, null)) {
                        onSpeakingChanged(null)
                    }
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId != null && current.compareAndSet(utteranceId, null)) {
                        onSpeakingChanged(null)
                    }
                }
            })
        }.onFailure {
            failed = true
            ready = false
        }
    }

    /** Speaks [text], replacing whatever was being read. [utteranceId] identifies the message. */
    fun speak(text: String, utteranceId: String = "reply") {
        val clean = cleanForSpeech(text)
        if (clean.isEmpty()) return
        synchronized(lock) {
            if (failed) return
            current.set(utteranceId)
            onSpeakingChanged(utteranceId)
            if (!ready) {
                pending = clean to utteranceId
                return
            }
            startSpeaking(clean, utteranceId)
        }
    }

    private fun startSpeaking(clean: String, utteranceId: String) {
        runCatching {
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.onFailure {
            if (current.compareAndSet(utteranceId, null)) onSpeakingChanged(null)
        }
    }

    fun stop() {
        synchronized(lock) {
            pending = null
            current.set(null)
            runCatching { tts?.stop() }
        }
        onSpeakingChanged(null)
    }

    fun shutdown() {
        synchronized(lock) {
            pending = null
            current.set(null)
            ready = false
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
        }
        onSpeakingChanged(null)
    }

    private fun cleanForSpeech(text: String): String = text
        .replace(Regex("```[\\s\\S]*?```"), " code block ")
        .replace(Regex("[`*#_>|~]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(3000)
}
