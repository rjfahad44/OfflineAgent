package com.fahad.offlineagent.agent

import android.content.Context
import com.fahad.offlineagent.data.ModelFormat
import com.fahad.offlineagent.data.ModelStore
import com.fahad.offlineagent.data.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide model facade. Picks the backend for the active model's
 * [com.fahad.offlineagent.data.StoredModel.format] (LiteRT-LM for `.litertlm`,
 * llama.cpp for `.gguf`) and keeps one loaded at a time.
 *
 * The loaded model lives for the whole app process (owned by AppContainer), so
 * recreating the Activity or ViewModel never reloads the weights.
 */
class AgentEngine(
    context: Context,
    private val store: ModelStore,
    private val tools: AgentTools,
    private val settings: SettingsStore,
) {
    private val appContext = context.applicationContext
    private val lock = Mutex()
    @Volatile
    private var backend: ChatBackend? = null

    /** Id of the model file currently loaded in [backend], if any. */
    @Volatile
    var loadedModelId: String? = null
        private set

    val isLoaded: Boolean get() = backend != null

    /** Capabilities of the model that is currently loaded. */
    val capabilities: ModelCapabilities get() = backend?.capabilities ?: ModelCapabilities.TextOnly

    /** Context window in tokens of the loaded engine (0 when no model is loaded). */
    val contextWindow: Int get() = backend?.contextWindow ?: 0

    /** Tokens currently occupying the loaded model's context. */
    val contextUsed: Int
        get() = runCatching { backend?.contextUsed() ?: 0 }.getOrDefault(0)

    /** Token usage of the most recent finished reply, if any. */
    val lastUsage: TokenUsage? get() = runCatching { backend?.lastUsage() }.getOrNull()

    /** Heavy (can take ~10 s). Safe to call repeatedly; already-loaded models are kept. */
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
        loadedModelId = model.id
    }

    private suspend fun tearDownLocked() {
        val b = backend
        backend = null
        loadedModelId = null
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
    fun stream(request: ChatRequest): Flow<StreamEvent> {
        val b = checkNotNull(backend) { "Engine not initialized" }
        tools.beginRequest(request.text)
        return b.stream(request)
    }

    /**
     * Immediately wakes the native engine and asks it to stop generating.
     * Safe to call from the main thread while a reply is streaming; it never
     * waits on the generation lock so a single UI tap stops within milliseconds.
     */
    fun stopGeneration() {
        runCatching { backend?.stopGeneration() }
    }

    /** Loads a saved conversation into the model so it can be continued. */
    suspend fun hydrate(turns: List<ChatTurn>) = lock.withLock {
        backend?.hydrate(turns)
    }

    /** Fresh chat: drops the model-side history and rebuilds with current settings. */
    suspend fun resetConversation() = lock.withLock {
        backend?.resetConversation()
    }

    suspend fun close() = lock.withLock {
        tearDownLocked()
    }
}
