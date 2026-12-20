package com.fahad.offlineagent.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Thin wrapper around the platform [SpeechRecognizer] for voice dictation.
 *
 * `EXTRA_PREFER_OFFLINE` asks the recognizer to stay on-device; when the phone
 * has an offline recognizer installed (most modern devices do) no audio leaves
 * the phone. If no recognizer exists the mic is hidden by the UI.
 *
 * Must be created and used on the main thread.
 */
class Dictation(
    context: Context,
    private val onText: (String) -> Unit,
    private val onListening: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) : RecognitionListener {

    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null

    val isAvailable: Boolean get() = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun start() {
        if (!isAvailable) {
            onError("Voice input is not available on this device")
            return
        }
        release()
        val r = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
        if (r == null) {
            onError("Could not start voice input")
            return
        }
        r.setRecognitionListener(this)
        recognizer = r
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }
        val started = runCatching { r.startListening(intent) }.isSuccess
        if (!started) {
            release()
            onError("Could not start voice input")
            return
        }
        onListening(true)
    }

    fun stop() {
        release()
        onListening(false)
    }

    fun destroy() = release()

    private fun release() {
        recognizer?.let { r ->
            runCatching { r.stopListening() }
            runCatching { r.cancel() }
            runCatching { r.destroy() }
        }
        recognizer = null
    }

    private fun finish(text: String?) {
        release()
        onListening(false)
        val clean = text?.trim().orEmpty()
        if (clean.isEmpty()) onError("Nothing was heard") else onText(clean)
    }

    override fun onReadyForSpeech(params: Bundle?) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit
    override fun onPartialResults(partialResults: Bundle?) = Unit

    override fun onResults(results: Bundle?) {
        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        finish(list?.firstOrNull())
    }

    override fun onError(error: Int) {
        release()
        onListening(false)
        onError(messageFor(error))
    }

    private fun messageFor(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "Microphone error"
        SpeechRecognizer.ERROR_CLIENT -> "Voice input stopped"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER,
        -> "Voice input needs a recognizer that this device does not have"
        SpeechRecognizer.ERROR_NO_MATCH -> "Nothing was heard"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Voice input is busy"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected"
        else -> "Voice input failed"
    }
}
