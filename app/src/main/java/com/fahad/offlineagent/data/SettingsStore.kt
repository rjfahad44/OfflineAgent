package com.fahad.offlineagent.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { System, Light, Dark }

/**
 * Persisted user preferences: sampling parameters, editable system prompt,
 * appearance and the last opened thread. Plain SharedPreferences so no extra
 * dependency is required. Theme is exposed as a StateFlow so the activity can
 * recompose immediately when it changes.
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("agent_settings", Context.MODE_PRIVATE)

    private val _theme = MutableStateFlow(readTheme())
    val theme: StateFlow<ThemeMode> = _theme.asStateFlow()

    data class Snapshot(
        val temperature: Float = 0.7f,
        val topK: Int = 40,
        val topP: Float = 0.95f,
        /** Null means "use the built-in default prompt". */
        val customPrompt: String? = null,
        val lastThreadId: Long = -1L,
        /** Which engine (LiteRT-LM or GGUF) the chat currently uses. */
        val modelFormat: ModelFormat = ModelFormat.LiteRtLm,
        /** Id of the active entry in the model library; null picks the newest of [modelFormat]. */
        val activeModelId: String? = null,
        /** Context window (input + output tokens) requested when the model loads. */
        val contextSize: Int = ModelLimits.DEFAULT_CONTEXT,
        /** Read assistant replies aloud with the system text-to-speech engine. */
        val speakReplies: Boolean = false,
        /** Remember durable facts from chats across conversations. */
        val memoryEnabled: Boolean = true,
    ) {
        fun effectivePrompt(defaultPrompt: String): String =
            customPrompt?.takeIf { it.isNotBlank() } ?: defaultPrompt
    }

    fun get(): Snapshot = Snapshot(
        temperature = prefs.getFloat(KEY_TEMP, 0.7f),
        topK = prefs.getInt(KEY_TOP_K, 40),
        topP = prefs.getFloat(KEY_TOP_P, 0.95f),
        customPrompt = prefs.getString(KEY_PROMPT, null),
        lastThreadId = prefs.getLong(KEY_THREAD, -1L),
        modelFormat = runCatching {
            ModelFormat.valueOf(prefs.getString(KEY_FORMAT, ModelFormat.LiteRtLm.name) ?: ModelFormat.LiteRtLm.name)
        }.getOrDefault(ModelFormat.LiteRtLm),
        activeModelId = prefs.getString(KEY_MODEL_ID, null)?.takeIf { it.isNotBlank() },
        contextSize = prefs.getInt(KEY_CONTEXT, ModelLimits.DEFAULT_CONTEXT).coerceAtLeast(1),
        speakReplies = prefs.getBoolean(KEY_SPEAK, false),
        memoryEnabled = prefs.getBoolean(KEY_MEMORY, true),
    )

    fun update(
        temperature: Float? = null,
        topK: Int? = null,
        topP: Float? = null,
        customPrompt: String? = null,
        lastThreadId: Long? = null,
        modelFormat: ModelFormat? = null,
        activeModelId: String? = null,
        contextSize: Int? = null,
        speakReplies: Boolean? = null,
        memoryEnabled: Boolean? = null,
    ) {
        prefs.edit().apply {
            temperature?.let { putFloat(KEY_TEMP, it) }
            topK?.let { putInt(KEY_TOP_K, it) }
            topP?.let { putFloat(KEY_TOP_P, it) }
            if (customPrompt !== null) putString(KEY_PROMPT, customPrompt.ifBlank { null })
            lastThreadId?.let { putLong(KEY_THREAD, it) }
            modelFormat?.let { putString(KEY_FORMAT, it.name) }
            activeModelId?.let { putString(KEY_MODEL_ID, it) }
            contextSize?.let { putInt(KEY_CONTEXT, it) }
            speakReplies?.let { putBoolean(KEY_SPEAK, it) }
            memoryEnabled?.let { putBoolean(KEY_MEMORY, it) }
            apply()
        }
    }

    fun clearActiveModel() {
        prefs.edit().remove(KEY_MODEL_ID).apply()
    }

    fun clearPromptOverride() = prefs.edit().remove(KEY_PROMPT).apply()

    fun setTheme(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.name).apply()
        _theme.value = mode
    }

    private fun readTheme(): ThemeMode = runCatching {
        ThemeMode.valueOf(prefs.getString(KEY_THEME, ThemeMode.System.name) ?: ThemeMode.System.name)
    }.getOrDefault(ThemeMode.System)

    companion object {
        private const val KEY_TEMP = "temperature"
        private const val KEY_TOP_K = "top_k"
        private const val KEY_TOP_P = "top_p"
        private const val KEY_PROMPT = "system_prompt"
        private const val KEY_THREAD = "last_thread_id"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_FORMAT = "model_format"
        private const val KEY_MODEL_ID = "active_model_id"
        private const val KEY_CONTEXT = "context_size"
        private const val KEY_SPEAK = "speak_replies"
        private const val KEY_MEMORY = "memory_enabled"
    }
}
