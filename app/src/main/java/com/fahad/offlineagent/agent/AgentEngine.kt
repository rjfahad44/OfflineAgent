package com.fahad.offlineagent.agent

import android.content.Context
import com.fahad.offlineagent.data.ModelFormat
import com.fahad.offlineagent.data.StoredModel
import com.fahad.offlineagent.data.ModelStore
import com.fahad.offlineagent.data.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide model facade. Picks the backend for the active model's
 * [com.fahad.offlineagent.data.StoredModel.format] (LiteRT-LM for `.litertlm`,
 * llama.cpp for `.gguf`) and keeps one loaded at a time.
 */
class AgentEngine(
    context: Context,
    private val store: ModelStore,
    private val tools: AgentTools,
    private val settings: SettingsStore,
) {
    private val appContext = context.applicationContext
    private val lock = Mutex()
    private var backend: ChatBackend? = null

    val isLoaded: Boolean get() = backend != null

    /** Capabilities of the model that is currently loaded. */
    val capabilities: ModelCapabilities get() = backend?.capabilities ?: ModelCapabilities.TextOnly

    /** Heavy (can take ~10 s). Safe to call repeatedly. */
    suspend fun initialize() = lock.withLock {
        if (backend == null) buildLocked()
    }

    /** Close whatever is loaded and load the active model file again. */
    suspend fun reload() = lock.withLock {
        tearDownLocked()
        buildLocked()
    }

    private suspend fun buildLocked() {
        val snap = settings.get()
        val model = store.resolveActive(snap.activeModelId, snap.modelFormat)
            ?: error("No model is installed")
        if (snap.activeModelId != model.id || snap.modelFormat != model.format) {
            settings.update(activeModelId = model.id, modelFormat = model.format)
        }
        val b: ChatBackend = when (model.format) {
            ModelFormat.LiteRtLm -> LiteRtBackend(appContext, store, tools, settings, model)
            ModelFormat.Gguf -> GgufBackend(store, tools, settings, model)
        }
        try {
            b.load()
        } catch (t: Throwable) {
            runCatching { b.close() }
            throw t
        }
        backend = b
    }

    private suspend fun tearDownLocked() {
        val b = backend
        backend = null
        runCatching { b?.close() }
    }

    /** Rebuild the model conversation with the latest settings (prompt/sampling). */
    suspend fun applySettings() = lock.withLock {
        backend?.applySettings()
    }

    /**
     * Streams the reply. Cancelling the collector stops generation.
     *
     * The user's message is recorded on [AgentTools] first so any tool the model
     * decides to call is validated against what the user actually asked for.
     */
    fun stream(request: ChatRequest): Flow<String> {
        val b = checkNotNull(backend) { "Engine not initialized" }
        tools.beginRequest(request.text)
        return b.stream(request)
    }

    /** Fresh chat: drops the model-side history and rebuilds with current settings. */
    suspend fun resetConversation() = lock.withLock {
        backend?.resetConversation()
    }

    suspend fun close() = lock.withLock {
        tearDownLocked()
    }
}
