package com.fahad.offlineagent.ui

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.fahad.offlineagent.AgentApp
import com.fahad.offlineagent.agent.AgentEngine
import com.fahad.offlineagent.agent.ChatRequest
import com.fahad.offlineagent.agent.ChatTurn
import com.fahad.offlineagent.agent.ModelCapabilities
import com.fahad.offlineagent.agent.ModelOutput
import com.fahad.offlineagent.agent.ParsedOutput
import com.fahad.offlineagent.agent.StreamEvent
import com.fahad.offlineagent.agent.ToolLabelCatalog
import com.fahad.offlineagent.data.HistoryDao
import com.fahad.offlineagent.data.MemoryManager
import com.fahad.offlineagent.data.MessageEntity
import com.fahad.offlineagent.data.ModelCatalog
import com.fahad.offlineagent.data.ModelDownloader
import com.fahad.offlineagent.data.ModelFormat
import com.fahad.offlineagent.data.ModelLimits
import com.fahad.offlineagent.data.ModelStore
import com.fahad.offlineagent.data.NoteDao
import com.fahad.offlineagent.data.SettingsStore
import com.fahad.offlineagent.data.StoredModel
import com.fahad.offlineagent.data.ThemeMode
import com.fahad.offlineagent.data.ThreadEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class Role { User, Agent }
enum class Phase { NeedsModel, Loading, Ready, Error }
enum class Screen { Chat, Notes, Settings }
enum class ModelBusy { Idle, Downloading, Importing, Loading }

enum class ToolActivityState { Running, Done, Failed }

@Immutable
data class ToolActivityUi(
    val id: Long,
    val progressLabel: String,
    val doneLabel: String,
    val failedLabel: String,
    val state: ToolActivityState = ToolActivityState.Running,
)

@Immutable
data class ChatMessage(
    val id: Long,
    val role: Role,
    val text: String,
    val streaming: Boolean = false,
    /** Collapsible reasoning text streamed before the visible answer. */
    val thinking: String = "",
    val thinkingStreaming: Boolean = false,
    /** Friendly labels for tool calls; raw tool JSON is never displayed. */
    val tools: List<ToolActivityUi> = emptyList(),
    /** Local file path of the image attached to a user message, if any. */
    val imagePath: String? = null,
    /** Epoch millis when the message was sent / completed. */
    val timestamp: Long = System.currentTimeMillis(),
    /** Live activity label while streaming ("Thinking…", "Generating…"). */
    val activity: String? = null,
    // Token usage / speed statistics of an assistant reply.
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val durationMs: Long = 0,
    val tokensPerSec: Float = 0f,
    /** Room message id once persisted, used to edit/truncate history. */
    val dbId: Long? = null,
) {
    val totalTokens: Int get() = inputTokens + outputTokens
}

data class ThreadUi(val id: Long, val title: String, val updatedAt: Long)
data class NoteUi(val id: Long, val text: String, val createdAt: Long)

/** One entry of the previously added model library. */
data class ModelItemUi(
    val id: String,
    val name: String,
    val format: ModelFormat,
    val sizeBytes: Long,
    val sizeText: String,
    val active: Boolean,
)

/** One entry of the built-in recommended model catalog. */
data class CatalogModelUi(
    val catalogId: String,
    val name: String,
    val description: String,
    val formatLabel: String,
    val sizeText: String,
    val tags: List<String>,
    val installedModelId: String?,
    val active: Boolean,
    val downloading: Boolean,
)

data class SettingsUi(
    val temperature: Float,
    val topK: Int,
    val topP: Float,
    val customPrompt: String?,
    /** Engine of the active model (or the preferred one when none is added yet). */
    val format: ModelFormat,
    /** Previously added models, newest first. */
    val models: List<ModelItemUi>,
    /** Built-in recommended models ready for one-click download. */
    val catalog: List<CatalogModelUi>,
    val modelInfo: String,
    val modelBytes: Long,
    val theme: ThemeMode,
    /** Context window in tokens, clamped to the active model's supported range. */
    val contextSize: Int,
    val contextMin: Int,
    val contextMax: Int,
    val contextStep: Int,
    /** False when the active model has a fixed context window. */
    val contextAdjustable: Boolean,
    /** File name of the GGUF vision projector attached to the active model. */
    val mmprojName: String?,
    /** Read assistant replies aloud with text-to-speech. */
    val speakReplies: Boolean,
    /** Persistent cross-chat memory. */
    val memoryEnabled: Boolean,
    val memoryCount: Int,
)

@Immutable
data class ChatUiState(
    val phase: Phase = Phase.Loading,
    val screen: Screen = Screen.Chat,
    val messages: List<ChatMessage> = emptyList(),
    val threads: List<ThreadUi> = emptyList(),
    val activeThreadId: Long? = null,
    /** Thread attached to the live model conversation. */
    val modelThreadId: Long? = null,
    val generating: Boolean = false,
    val modelProgress: Float? = null,
    val error: String? = null,
    val notes: List<NoteUi> = emptyList(),
    val settings: SettingsUi? = null,
    val modelBusy: ModelBusy = ModelBusy.Idle,
    val notice: String? = null,
    /** Capabilities of the loaded model, detected from the model itself. */
    val capabilities: ModelCapabilities = ModelCapabilities.TextOnly,
    /** Image attached to the next message, waiting to be sent. */
    val pendingImage: String? = null,
    /** Device speech recognizer is available (mic button shown). */
    val voiceAvailable: Boolean = false,
    /** Speech recognition is listening right now. */
    val listening: Boolean = false,
    /** Transcript handed from the recognizer to the composer. */
    val dictationText: String? = null,
    /** Loaded engine's full context window in tokens (0 while no model). */
    val contextWindow: Int = 0,
    /** Tokens currently used in the loaded engine's context. */
    val contextUsed: Int = 0,
    /** Message currently being read aloud, if any. */
    val speakingMessageId: Long? = null,
) {
    val contextRemaining: Int get() = (contextWindow - contextUsed).coerceAtLeast(0)
}

class ChatViewModel(
    private val agent: AgentEngine,
    private val store: ModelStore,
    private val downloader: ModelDownloader,
    private val settings: SettingsStore,
    private val history: HistoryDao,
    private val notes: NoteDao,
    private val memory: MemoryManager,
    context: Context,
) : ViewModel() {

    private val appContext = context.applicationContext

    @Volatile
    private var modelLimits: ModelLimits = ModelLimits.Default

    @Volatile
    private var downloadingCatalogId: String? = null

    private val initialSnapshot = settings.get()
    private val initialActive = store.resolveActive(initialSnapshot.activeModelId, initialSnapshot.modelFormat)

    private val _ui = MutableStateFlow(
        ChatUiState(
            phase = if (initialActive != null) Phase.Loading else Phase.NeedsModel,
            settings = buildSettingsUi(
                limits = ModelLimits.Default,
                s = initialSnapshot,
                models = store.list(),
                active = initialActive,
                memoryCount = 0,
            ),
        )
    )
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    private val dictation = Dictation(
        appContext,
        onText = { text -> _ui.update { it.copy(dictationText = text, listening = false) } },
        onListening = { listening -> _ui.update { it.copy(listening = listening) } },
        onError = { message -> _ui.update { it.copy(listening = false, notice = message) } },
    )

    private val speaker = Speaker(appContext) { utteranceId ->
        val id = utteranceId?.toLongOrNull()
        _ui.update { it.copy(speakingMessageId = id) }
    }

    @Volatile private var genJob: Job? = null
    @Volatile private var tickerJob: Job? = null
    private var navJob: Job? = null
    private var modelJob: Job? = null
    private var settingsJob: Job? = null

    /** Serialises operations that touch the backend conversation (hydrate/reset/stream/reload). */
    private val conversationLock = Mutex()

    /** Which saved thread the backend conversation currently represents. */
    @Volatile private var backendThreadId: Long? = null

    /** Monotonic token for the active generation; old jobs check it before touching the UI. */
    @Volatile private var activeGenId = 0L
    /** Generation token that the user explicitly stopped (so partial/empty replies are not spoken). */
    @Volatile private var stopGenId = 0L
    private var genCounter = 0L
    private var nextId = 0L
    private var currentTitle: String? = null

    /** Invalidates in-flight navigation (open/new/delete) operations. */
    private var navSeq = 0L

    init {
        _ui.update { it.copy(voiceAvailable = dictation.isAvailable) }
        val active = initialActive
        if (active != null) {
            if (initialSnapshot.activeModelId != active.id || initialSnapshot.modelFormat != active.format) {
                settings.update(activeModelId = active.id, modelFormat = active.format)
            }
            val same = agent.isLoaded && agent.loadedModelId == active.id
            if (same) {
                // The model already lives in this process (rotation, returning to the app):
                // skip the expensive reload entirely.
                _ui.update {
                    it.copy(
                        phase = Phase.Ready,
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        capabilities = agent.capabilities,
                        contextWindow = agent.contextWindow,
                        contextUsed = agent.contextUsed,
                    )
                }
                restoreLastThread()
                loadSettings()
            } else {
                loadEngine()
            }
        } else {
            loadSettings()
        }
    }

    override fun onCleared() {
        if (_ui.value.generating) runCatching { agent.stopGeneration() }
        dictation.destroy()
        speaker.shutdown()
        super.onCleared()
    }

    private fun buildModelItems(
        models: List<StoredModel>,
        active: StoredModel?,
    ): List<ModelItemUi> = models.map { m ->
        ModelItemUi(
            id = m.id,
            name = m.name,
            format = m.format,
            sizeBytes = m.sizeBytes,
            sizeText = ModelStore.humanSize(m.sizeBytes),
            active = m.id == active?.id,
        )
    }

    private fun buildCatalog(models: List<StoredModel>, active: StoredModel?): List<CatalogModelUi> {
        val downloading = downloadingCatalogId
        return ModelCatalog.recommended.map { rec ->
            val installed = models.firstOrNull { m ->
                m.format == rec.format && (
                    m.name.equals(rec.fileName, ignoreCase = true) ||
                        m.name.equals(rec.name, ignoreCase = true) ||
                        m.name.equals(rec.fileName.substringBeforeLast('.'), ignoreCase = true)
                    )
            }
            CatalogModelUi(
                catalogId = rec.id,
                name = rec.name,
                description = rec.description,
                formatLabel = rec.format.label,
                sizeText = rec.sizeText,
                tags = rec.tags,
                installedModelId = installed?.id,
                active = installed != null && installed.id == active?.id,
                downloading = downloading == rec.id,
            )
        }
    }

    private fun activeModelInfo(active: StoredModel?): String =
        active?.let { "${ModelStore.humanSize(it.sizeBytes)} · ${it.name}" } ?: "No model installed"

    private fun buildSettingsUi(
        limits: ModelLimits = modelLimits,
        s: SettingsStore.Snapshot = settings.get(),
        models: List<StoredModel> = store.list(),
        active: StoredModel? = store.resolveActive(s.activeModelId, s.modelFormat),
        memoryCount: Int = 0,
    ): SettingsUi = SettingsUi(
        temperature = s.temperature,
        topK = s.topK,
        topP = s.topP,
        customPrompt = s.customPrompt,
        format = active?.format ?: s.modelFormat,
        models = buildModelItems(models, active),
        catalog = buildCatalog(models, active),
        modelInfo = activeModelInfo(active),
        modelBytes = active?.sizeBytes ?: 0L,
        theme = settings.theme.value,
        contextSize = limits.clamp(s.contextSize),
        contextMin = limits.min,
        contextMax = limits.max,
        contextStep = limits.step,
        contextAdjustable = limits.adjustable,
        mmprojName = active?.mmprojFileName,
        speakReplies = s.speakReplies,
        memoryEnabled = s.memoryEnabled,
        memoryCount = memoryCount,
    )

    /** Updates the model parts of the settings UI immediately after a selection/import. */
    private fun applyActiveModelUi(active: StoredModel?, models: List<StoredModel> = store.list()) {
        _ui.update { state ->
            val s = state.settings ?: return@update state
            state.copy(
                capabilities = ModelCapabilities.TextOnly,
                pendingImage = null,
                settings = s.copy(
                    format = active?.format ?: s.format,
                    models = buildModelItems(models, active),
                    catalog = buildCatalog(models, active),
                    modelInfo = activeModelInfo(active),
                    modelBytes = active?.sizeBytes ?: 0L,
                    mmprojName = active?.mmprojFileName,
                ),
            )
        }
    }

    /** Runs a model lifecycle operation as the single tracked model job. */
    private fun startModelJob(block: suspend () -> Unit) {
        val previous = modelJob
        previous?.cancel()
        modelJob = viewModelScope.launch {
            previous?.join()
            block()
        }
    }

    private fun updateContextFromAgent() {
        val window = agent.contextWindow
        val used = agent.contextUsed
        _ui.update { s ->
            val w = if (window > 0) window else s.contextWindow
            if (window <= 0 && used <= 0) s
            else s.copy(
                contextWindow = w,
                contextUsed = if (w > 0) used.coerceIn(0, w) else used.coerceAtLeast(0),
            )
        }
    }

    fun loadEngine() {
        _ui.update {
            it.copy(
                phase = Phase.Loading,
                modelBusy = ModelBusy.Loading,
                modelProgress = null,
                error = null,
                notice = null,
            )
        }
        startModelJob {
            val failure: Throwable? = try {
                val snap = settings.get()
                val activeNow = store.resolveActive(snap.activeModelId, snap.modelFormat)
                if (agent.isLoaded && activeNow != null && agent.loadedModelId != activeNow.id) {
                    conversationLock.withLock { agent.reload() }
                } else {
                    agent.initialize()
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                t
            }
            currentCoroutineContext().ensureActive()
            if (failure == null) {
                backendThreadId = null
                _ui.update {
                    it.copy(
                        phase = Phase.Ready,
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        generating = false,
                        capabilities = agent.capabilities,
                        contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: it.contextWindow,
                        contextUsed = agent.contextUsed,
                        pendingImage = null,
                    )
                }
                loadSettings()
                restoreLastThread()
            } else {
                _ui.update {
                    it.copy(
                        phase = Phase.Error,
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        generating = false,
                        capabilities = ModelCapabilities.TextOnly,
                        pendingImage = null,
                        error = failure.message ?: "Could not load the model",
                    )
                }
            }
        }
    }

    // ---- Model management -------------------------------------------------

    /** Switches to an already-added model and reloads the engine with it. */
    fun selectModel(id: String) {
        val model = store.find(id) ?: return
        val snap = settings.get()
        val current = store.resolveActive(snap.activeModelId, snap.modelFormat)
        if (current?.id == model.id && _ui.value.phase == Phase.Ready) return
        if (current?.id == model.id && _ui.value.phase == Phase.Loading) return
        if (_ui.value.modelBusy == ModelBusy.Downloading || _ui.value.modelBusy == ModelBusy.Importing) return

        settings.update(activeModelId = model.id, modelFormat = model.format)
        applyActiveModelUi(model)
        _ui.update { it.copy(notice = null, error = null) }
        if (agent.isLoaded && agent.loadedModelId == model.id) {
            // Already in memory: no reload needed.
            _ui.update {
                it.copy(
                    phase = Phase.Ready,
                    modelBusy = ModelBusy.Idle,
                    modelProgress = null,
                    capabilities = agent.capabilities,
                    contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: it.contextWindow,
                    contextUsed = agent.contextUsed,
                )
            }
            loadSettings()
            hydrateActiveThread()
        } else {
            startModelJob { reloadModel() }
            loadSettings()
        }
    }

    /**
     * Error escape hatch: close whatever failed and open the model picker
     * (added models list + file chooser) instead of blindly switching to the
     * other engine.
     */
    fun chooseAnotherModel() {
        val g = genJob
        genJob = null
        tickerJob?.cancel()
        tickerJob = null
        activeGenId = 0
        navSeq++
        if (g != null) {
            g.cancel()
        }
        speaker.stop()
        _ui.update {
            it.copy(
                phase = Phase.Loading,
                modelBusy = ModelBusy.Loading,
                modelProgress = null,
                generating = false,
                error = null,
                notice = null,
                screen = Screen.Chat,
                contextUsed = 0,
                contextWindow = 0,
            )
        }
        startModelJob {
            g?.cancelAndJoin()
            conversationLock.withLock { agent.close() }
            backendThreadId = null
            currentCoroutineContext().ensureActive()
            _ui.update {
                it.copy(
                    phase = Phase.NeedsModel,
                    modelBusy = ModelBusy.Idle,
                    modelProgress = null,
                    messages = emptyList(),
                    activeThreadId = null,
                    modelThreadId = null,
                    generating = false,
                    capabilities = ModelCapabilities.TextOnly,
                    pendingImage = null,
                )
            }
            loadSettings()
        }
    }

    fun importModel(uri: Uri) {
        if (_ui.value.modelBusy != ModelBusy.Idle) return
        downloadingCatalogId = null
        _ui.update { it.copy(modelBusy = ModelBusy.Importing, modelProgress = 0f, error = null, notice = null) }
        startModelJob {
            try {
                val format = withContext(Dispatchers.IO) { store.detectFormat(uri) }
                val model = store.importFrom(uri, format) { p -> _ui.update { s -> s.copy(modelProgress = p) } }
                currentCoroutineContext().ensureActive()
                settings.update(activeModelId = model.id, modelFormat = model.format)
                applyActiveModelUi(model)
                loadSettings()
                reloadModel()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                downloadingCatalogId = null
                _ui.update {
                    it.copy(
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        error = t.message ?: "Could not import the model",
                    )
                }
                loadSettings()
            }
        }
    }

    fun downloadModel(url: String, format: ModelFormat) {
        if (_ui.value.modelBusy != ModelBusy.Idle) return
        startDownload(url, format, preferredName = null, catalogId = null)
    }

    /** One-click download of a built-in recommended model. */
    fun downloadRecommended(catalogId: String) {
        if (_ui.value.modelBusy != ModelBusy.Idle) return
        val rec = ModelCatalog.recommended.firstOrNull { it.id == catalogId } ?: return
        startDownload(rec.url, rec.format, preferredName = rec.fileName, catalogId = rec.id)
    }

    private fun startDownload(
        url: String,
        format: ModelFormat,
        preferredName: String?,
        catalogId: String?,
    ) {
        downloadingCatalogId = catalogId
        val snap = settings.get()
        val models = store.list()
        val activeModel = store.resolveActive(snap.activeModelId, snap.modelFormat)
        _ui.update { s ->
            s.copy(
                modelBusy = ModelBusy.Downloading,
                modelProgress = 0f,
                error = null,
                notice = null,
                settings = s.settings?.copy(catalog = buildCatalog(models, activeModel)),
            )
        }
        startModelJob {
            try {
                val model = downloader.download(url, format, preferredName) { p ->
                    _ui.update { s -> s.copy(modelProgress = p) }
                }
                currentCoroutineContext().ensureActive()
                downloadingCatalogId = null
                settings.update(activeModelId = model.id, modelFormat = model.format)
                applyActiveModelUi(model)
                loadSettings()
                reloadModel()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                downloadingCatalogId = null
                _ui.update {
                    it.copy(
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        error = t.message ?: "Could not download the model",
                    )
                }
                loadSettings()
            }
        }
    }

    /** Adds the GGUF multimodal projector (mmproj) that enables image input. */
    fun importMmproj(uri: Uri) {
        val snap = settings.get()
        val active = store.resolveActive(snap.activeModelId, snap.modelFormat) ?: return
        if (active.format != ModelFormat.Gguf) return
        startModelJob {
            _ui.update { it.copy(modelBusy = ModelBusy.Importing, notice = null, error = null) }
            try {
                withContext(Dispatchers.IO) { store.attachMmproj(active.id, uri) }
                currentCoroutineContext().ensureActive()
                applyActiveModelUi(store.find(active.id) ?: active)
                loadSettings()
                reloadModel()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _ui.update {
                    it.copy(
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        notice = "Could not add the vision projector: ${t.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    fun removeMmproj() {
        val snap = settings.get()
        val active = store.resolveActive(snap.activeModelId, snap.modelFormat) ?: return
        if (active.format != ModelFormat.Gguf) return
        startModelJob {
            try {
                withContext(Dispatchers.IO) { store.detachMmproj(active.id) }
                currentCoroutineContext().ensureActive()
                applyActiveModelUi(store.find(active.id) ?: active)
                loadSettings()
                reloadModel()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _ui.update { it.copy(notice = "Could not remove the vision projector: ${t.message ?: "unknown error"}") }
            }
        }
    }

    fun cancelModelTask() {
        val job = modelJob ?: return
        modelJob = null
        job.cancel()
        downloadingCatalogId = null
        _ui.update { it.copy(modelBusy = ModelBusy.Idle, modelProgress = null) }
        viewModelScope.launch {
            job.join()
            if (modelJob != null) return@launch
            val s = _ui.value
            if (s.phase == Phase.Loading) {
                val snap = settings.get()
                val active = store.resolveActive(snap.activeModelId, snap.modelFormat)
                if (active == null) {
                    _ui.update {
                        it.copy(
                            phase = Phase.NeedsModel,
                            modelBusy = ModelBusy.Idle,
                            modelProgress = null,
                            capabilities = ModelCapabilities.TextOnly,
                        )
                    }
                } else if (agent.isLoaded && agent.loadedModelId == active.id) {
                    _ui.update {
                        it.copy(
                            phase = Phase.Ready,
                            modelBusy = ModelBusy.Idle,
                            modelProgress = null,
                            capabilities = agent.capabilities,
                            contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: it.contextWindow,
                            contextUsed = agent.contextUsed,
                        )
                    }
                } else {
                    _ui.update {
                        it.copy(
                            phase = Phase.Error,
                            modelBusy = ModelBusy.Idle,
                            modelProgress = null,
                            error = it.error ?: "Model loading cancelled",
                        )
                    }
                }
            } else {
                _ui.update { it.copy(modelBusy = ModelBusy.Idle, modelProgress = null) }
            }
            loadSettings()
        }
    }

    private suspend fun reloadModel() {
        val g = genJob
        genJob = null
        tickerJob?.cancel()
        tickerJob = null
        activeGenId = 0
        if (g != null) {
            agent.stopGeneration()
            g.cancel()
        }
        g?.cancelAndJoin()
        speaker.stop()
        _ui.update {
            it.copy(
                phase = Phase.Loading,
                modelBusy = ModelBusy.Loading,
                modelProgress = null,
                generating = false,
                error = null,
                notice = null,
            )
        }
        val failure: Throwable? = try {
            conversationLock.withLock { agent.reload() }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            t
        }
        currentCoroutineContext().ensureActive()
        if (failure == null) {
            backendThreadId = null
            val threadId = _ui.value.activeThreadId
            var hydratedId: Long? = null
            var used = agent.contextUsed
            val window = agent.contextWindow
            if (threadId != null) {
                val rows = withContext(Dispatchers.IO) { history.messagesFor(threadId) }
                if (rows.isEmpty()) {
                    backendThreadId = threadId
                    hydratedId = threadId
                } else {
                    val turns = rows.mapNotNull { it.toBackendTurn() }
                    conversationLock.withLock {
                        if (_ui.value.activeThreadId == threadId && !_ui.value.generating) {
                            runCatching { agent.hydrate(turns) }
                            backendThreadId = threadId
                            hydratedId = threadId
                            used = agent.contextUsed
                        }
                    }
                }
            }
            _ui.update {
                it.copy(
                    phase = Phase.Ready,
                    modelBusy = ModelBusy.Idle,
                    modelProgress = null,
                    notice = "Model ready",
                    generating = false,
                    capabilities = agent.capabilities,
                    pendingImage = null,
                    error = null,
                    modelThreadId = hydratedId,
                    contextWindow = window.takeIf { w -> w > 0 } ?: it.contextWindow,
                    contextUsed = used,
                )
            }
            loadSettings()
            if (_ui.value.activeThreadId == null) restoreLastThread() else refreshThreads()
        } else {
            _ui.update {
                it.copy(
                    phase = Phase.Error,
                    modelBusy = ModelBusy.Idle,
                    modelProgress = null,
                    capabilities = ModelCapabilities.TextOnly,
                    pendingImage = null,
                    error = failure.message ?: "Could not load the model",
                    generating = false,
                )
            }
        }
    }

    /** Hydrates the currently open thread into a freshly loaded conversation. */
    private fun hydrateActiveThread() {
        val threadId = _ui.value.activeThreadId ?: return
        val seq = navSeq
        viewModelScope.launch {
            val rows = withContext(Dispatchers.IO) { history.messagesFor(threadId) }
            conversationLock.withLock {
                if (seq != navSeq || _ui.value.activeThreadId != threadId || _ui.value.generating) return@withLock
                if (backendThreadId == threadId) return@withLock
                val turns = rows.mapNotNull { it.toBackendTurn() }
                if (turns.isNotEmpty()) runCatching { agent.hydrate(turns) } else runCatching { agent.resetConversation() }
                backendThreadId = threadId
                _ui.update { s ->
                    if (s.activeThreadId != threadId) s else s.copy(
                        modelThreadId = threadId,
                        contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: s.contextWindow,
                        contextUsed = agent.contextUsed,
                    )
                }
            }
        }
    }

    /** Removes an added model; deleting the active one loads the next model (if any). */
    fun deleteModel(id: String) {
        val target = store.find(id) ?: return
        val snap = settings.get()
        val active = store.resolveActive(snap.activeModelId, snap.modelFormat)
        if (active != null && target.id != active.id) {
            viewModelScope.launch {
                withContext(Dispatchers.IO) { store.delete(target) }
                loadSettings()
            }
            return
        }
        removeActiveModel(target)
    }

    private fun removeActiveModel(target: StoredModel) {
        val next = store.list().firstOrNull { it.id != target.id }
        val g = genJob
        genJob = null
        tickerJob?.cancel()
        tickerJob = null
        activeGenId = 0
        if (g != null) {
            agent.stopGeneration()
            g.cancel()
        }
        _ui.update {
            it.copy(
                phase = Phase.Loading,
                modelBusy = ModelBusy.Loading,
                modelProgress = null,
                generating = false,
                error = null,
                notice = null,
            )
        }
        startModelJob {
            g?.cancelAndJoin()
            conversationLock.withLock { agent.close() }
            backendThreadId = null
            currentCoroutineContext().ensureActive()
            withContext(Dispatchers.IO) { store.delete(target) }
            if (next != null) {
                settings.update(activeModelId = next.id, modelFormat = next.format)
                applyActiveModelUi(next)
                loadSettings()
                reloadModel()
            } else {
                settings.clearActiveModel()
                val all = store.list()
                _ui.update {
                    it.copy(
                        phase = Phase.NeedsModel,
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        messages = emptyList(),
                        activeThreadId = null,
                        modelThreadId = null,
                        generating = false,
                        capabilities = ModelCapabilities.TextOnly,
                        pendingImage = null,
                        contextWindow = 0,
                        contextUsed = 0,
                        notice = "Model deleted",
                        error = null,
                        settings = it.settings?.copy(
                            models = buildModelItems(all, null),
                            catalog = buildCatalog(all, null),
                            modelInfo = activeModelInfo(null),
                            modelBytes = 0L,
                            mmprojName = null,
                        ),
                    )
                }
                loadSettings()
            }
        }
    }

    fun dismissNotice() = _ui.update { it.copy(notice = null, error = null) }

    /** Shows a transient message (used for permission / input errors). */
    fun postNotice(message: String) = _ui.update { it.copy(notice = message) }

    // ---- Appearance -------------------------------------------------------

    fun setTheme(mode: ThemeMode) {
        settings.setTheme(mode)
        _ui.update { s -> s.copy(settings = s.settings?.copy(theme = mode)) }
    }

    fun setSpeakReplies(enabled: Boolean) {
        settings.update(speakReplies = enabled)
        if (!enabled) speaker.stop()
        loadSettings()
    }

    /** Reads a single assistant reply aloud (or stops if it is already speaking). */
    fun toggleSpeak(messageId: Long) {
        val msg = _ui.value.messages.firstOrNull { it.id == messageId } ?: return
        if (msg.role != Role.Agent || msg.text.isBlank() || msg.streaming) return
        if (_ui.value.speakingMessageId == messageId) {
            speaker.stop()
        } else {
            speaker.speak(msg.text, messageId.toString())
        }
    }

    // ---- Persistent memory -------------------------------------------------

    fun setMemoryEnabled(enabled: Boolean) {
        settings.update(memoryEnabled = enabled)
        loadSettings()
    }

    fun clearMemories() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { memory.clear() }
            loadSettings()
            postNotice("Remembered facts cleared")
        }
    }

    /** Retrieves relevant remembered facts for [prompt] and stores new durable ones. */
    private suspend fun prepareMemory(prompt: String): String {
        if (!settings.get().memoryEnabled) return ""
        return try {
            val ctx = memory.contextFor(prompt)
            memory.remember(prompt)
            val count = memory.count()
            _ui.update { s -> s.settings?.let { st -> s.copy(settings = st.copy(memoryCount = count)) } ?: s }
            ctx
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ""
        }
    }

    // ---- Voice --------------------------------------------------------------

    fun startDictation() {
        val state = _ui.value
        if (state.phase != Phase.Ready || state.generating) return
        if (state.listening) dictation.stop() else dictation.start()
    }

    fun consumeDictation() = _ui.update { it.copy(dictationText = null) }

    // ---- Image attachment ---------------------------------------------------

    /** Copies a picked image into app storage and stages it for the next message. */
    fun attachImage(uri: Uri) {
        if (!_ui.value.capabilities.vision) {
            _ui.update {
                it.copy(notice = "The loaded model does not accept images. Load a vision model to attach photos.")
            }
            return
        }
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { runCatching { copyImageToApp(uri) }.getOrNull() }
            if (path == null) {
                _ui.update { it.copy(notice = "Could not attach that image") }
            } else {
                var replaced: String? = null
                _ui.update { s ->
                    replaced = s.pendingImage
                    s.copy(pendingImage = path, notice = null)
                }
                replaced?.takeIf { it != path }?.let { deleteRootedFile(it) }
            }
        }
    }

    fun clearPendingImage() {
        var path: String? = null
        _ui.update { s ->
            path = s.pendingImage
            s.copy(pendingImage = null)
        }
        path?.let { deleteRootedFile(it) }
    }

    /** Only deletes files inside our own chat-images directory. */
    private fun deleteRootedFile(path: String) = viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            val root = File(appContext.filesDir, "chat-images").canonicalFile
            val file = File(path).canonicalFile
            if (file.parentFile == root) file.delete()
        }
    }

    private fun copyImageToApp(uri: Uri): String {
        val dir = File(appContext.filesDir, "chat-images").apply { mkdirs() }
        val target = File(dir, "img-${System.currentTimeMillis()}.jpg")
        try {
            val input = appContext.contentResolver.openInputStream(uri) ?: error("Cannot open image")
            input.use { source ->
                target.outputStream().use { out -> source.copyTo(out, 1 shl 16) }
            }
            check(target.length() > 0L) { "Selected image is empty" }
            return target.absolutePath
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    // ---- Navigation -------------------------------------------------------

    fun showNotes() {
        loadNotes()
        _ui.update { it.copy(screen = Screen.Notes) }
    }

    fun showSettings() {
        loadSettings()
        _ui.update { it.copy(screen = Screen.Settings, notice = null) }
    }

    fun backToChat() = _ui.update { it.copy(screen = Screen.Chat) }

    // ---- Chat -------------------------------------------------------------

    /** Immediately stops native generation and cancels the collecting job. */
    private fun cancelGeneration() {
        tickerJob?.cancel()
        tickerJob = null
        val job = genJob
        if (job != null) {
            agent.stopGeneration()
            job.cancel()
        }
    }

    fun send(text: String) {
        val typed = text.trim()
        val initial = _ui.value
        val initialImage = initial.pendingImage
        if ((typed.isEmpty() && initialImage == null) || initial.generating || initial.phase != Phase.Ready) return
        // A navigation (open thread / new chat / restore) may still be loading rows.
        // Wait for it to settle so the message lands in the right conversation.
        val pendingNav = navJob
        if (pendingNav?.isActive == true) {
            viewModelScope.launch {
                pendingNav.join()
                send(text)
            }
            return
        }
        val state = _ui.value
        if (state.generating || state.phase != Phase.Ready) return
        val image = state.pendingImage
        if (typed.isEmpty() && image == null) return

        val prompt = typed.ifBlank { "What is in this image?" }
        val priorTurns = state.messages.mapNotNull { it.toTurn() }
        val existingThreadId = state.activeThreadId
        val userUiId = nextId
        val replyId = nextId + 1
        nextId += 2

        val now = System.currentTimeMillis()
        val userMsg = ChatMessage(userUiId, Role.User, prompt, imagePath = image, timestamp = now)
        val replyMsg = ChatMessage(
            replyId,
            Role.Agent,
            "",
            streaming = true,
            timestamp = now,
            activity = "Thinking…",
        )
        _ui.update {
            it.copy(
                messages = it.messages + userMsg + replyMsg,
                generating = true,
                pendingImage = null,
                screen = Screen.Chat,
                error = null,
            )
        }

        val token = ++genCounter
        activeGenId = token
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var threadId = existingThreadId ?: -1L
            try {
                val persisted = withContext(Dispatchers.IO) {
                    var id = threadId
                    if (id <= 0L) {
                        val t = System.currentTimeMillis()
                        val title = prompt.take(40).ifBlank { "New chat" }
                        id = history.insertThread(ThreadEntity(title = title, createdAt = t, updatedAt = t))
                        currentTitle = title
                        settings.update(lastThreadId = id)
                    }
                    val ts = System.currentTimeMillis()
                    val userDb = history.insertMessage(
                        MessageEntity(
                            threadId = id,
                            role = "user",
                            text = prompt,
                            createdAt = ts,
                            imagePath = image,
                        )
                    )
                    history.touchThreadTime(id, ts)
                    id to userDb
                }
                threadId = persisted.first
                val userDbId = persisted.second
                currentCoroutineContext().ensureActive()
                if (activeGenId == token) {
                    _ui.update { s ->
                        if (activeGenId != token) s
                        else s.copy(
                            activeThreadId = threadId,
                            messages = s.messages.map { m ->
                                if (m.id == userUiId) m.copy(dbId = userDbId) else m
                            },
                        )
                    }
                }

                val extra = withContext(Dispatchers.IO) { prepareMemory(prompt) }
                currentCoroutineContext().ensureActive()

                conversationLock.withLock {
                    if (activeGenId != token) return@withLock
                    if (backendThreadId != threadId) {
                        agent.hydrate(priorTurns)
                        backendThreadId = threadId
                    }
                    if (activeGenId == token) {
                        _ui.update { s -> if (activeGenId == token) s.copy(modelThreadId = threadId) else s }
                    }
                    generateReply(threadId, replyId, prompt, image, extra, token)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (activeGenId == token) publishError(replyId, t.message ?: "unknown error", token)
            } finally {
                if (activeGenId == token) {
                    genJob = null
                    _ui.update { it.copy(generating = false) }
                    updateContextFromAgent()
                    refreshThreads()
                }
            }
        }
        genJob = job
        job.start()
    }

    /** Edits a previously sent user message and regenerates the reply from that point. */
    fun editMessage(messageId: Long, newText: String) {
        val text = newText.trim()
        val state = _ui.value
        if (text.isEmpty() || state.phase != Phase.Ready) return
        val index = state.messages.indexOfFirst { it.id == messageId }
        if (index < 0) return
        val original = state.messages[index]
        if (original.role != Role.User) return
        if (text == original.text) return

        val oldGen = genJob
        if (state.generating || oldGen != null) {
            tickerJob?.cancel()
            tickerJob = null
            if (oldGen != null) {
                agent.stopGeneration()
                oldGen.cancel()
            }
        }
        speaker.stop()
        ++navSeq
        activeGenId = 0

        val threadId = state.activeThreadId
        val priorMessages = state.messages.take(index)
        val priorTurns = priorMessages.mapNotNull { it.toTurn() }
        val replyId = nextId++
        val token = ++genCounter
        activeGenId = token
        val now = System.currentTimeMillis()
        val edited = original.copy(text = text, timestamp = now, streaming = false)
        val reply = ChatMessage(
            replyId,
            Role.Agent,
            "",
            streaming = true,
            timestamp = now,
            activity = "Thinking…",
        )
        _ui.update { s ->
            s.copy(
                messages = priorMessages + edited + reply,
                generating = true,
                pendingImage = null,
                screen = Screen.Chat,
                error = null,
            )
        }

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                oldGen?.join()
                val dbId = original.dbId
                if (threadId != null && dbId != null) {
                    withContext(Dispatchers.IO) {
                        history.updateMessageText(dbId, text)
                        history.deleteMessagesAfter(threadId, dbId)
                        if (index == 0) {
                            val title = text.take(40).ifBlank { "New chat" }
                            currentTitle = title
                            history.touchThread(threadId, title, System.currentTimeMillis())
                        }
                    }
                }
                val extra = withContext(Dispatchers.IO) { prepareMemory(text) }
                currentCoroutineContext().ensureActive()
                conversationLock.withLock {
                    if (activeGenId != token) return@withLock
                    runCatching { agent.hydrate(priorTurns) }
                    backendThreadId = threadId
                    if (activeGenId == token) {
                        _ui.update { s ->
                            if (activeGenId != token) s
                            else s.copy(
                                modelThreadId = threadId,
                                contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: s.contextWindow,
                                contextUsed = agent.contextUsed,
                            )
                        }
                    }
                    generateReply(threadId ?: -1L, replyId, text, original.imagePath, extra, token)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (activeGenId == token) publishError(replyId, t.message ?: "unknown error", token)
            } finally {
                if (activeGenId == token) {
                    genJob = null
                    _ui.update { it.copy(generating = false) }
                    updateContextFromAgent()
                    refreshThreads()
                }
            }
        }
        genJob = job
        job.start()
    }

    /** Regenerates the reply for a given message ID (or its preceding user prompt). */
    fun regenerateMessage(messageId: Long) {
        val state = _ui.value
        if (state.generating || state.phase != Phase.Ready) return
        val index = state.messages.indexOfFirst { it.id == messageId }
        if (index < 0) return
        val targetMsg = state.messages[index]
        val userMsg = if (targetMsg.role == Role.User) targetMsg
        else state.messages.take(index).lastOrNull { it.role == Role.User } ?: return

        val oldGen = genJob
        if (state.generating || oldGen != null) {
            tickerJob?.cancel()
            tickerJob = null
            if (oldGen != null) {
                agent.stopGeneration()
                oldGen.cancel()
            }
        }
        speaker.stop()
        ++navSeq
        activeGenId = 0

        val userIndex = state.messages.indexOfFirst { it.id == userMsg.id }
        if (userIndex < 0) return
        val threadId = state.activeThreadId
        val priorMessages = state.messages.take(userIndex)
        val priorTurns = priorMessages.mapNotNull { it.toTurn() }
        val replyId = nextId++
        val token = ++genCounter
        activeGenId = token
        val now = System.currentTimeMillis()
        val reply = ChatMessage(
            replyId,
            Role.Agent,
            "",
            streaming = true,
            timestamp = now,
            activity = "Thinking…",
        )
        _ui.update { s ->
            s.copy(
                messages = priorMessages + userMsg + reply,
                generating = true,
                pendingImage = null,
                screen = Screen.Chat,
                error = null,
            )
        }

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                oldGen?.join()
                val dbId = userMsg.dbId
                if (threadId != null && dbId != null) {
                    withContext(Dispatchers.IO) {
                        history.deleteMessagesAfter(threadId, dbId)
                    }
                }
                val extra = withContext(Dispatchers.IO) { prepareMemory(userMsg.text) }
                currentCoroutineContext().ensureActive()
                conversationLock.withLock {
                    if (activeGenId != token) return@withLock
                    runCatching { agent.hydrate(priorTurns) }
                    backendThreadId = threadId
                    if (activeGenId == token) {
                        _ui.update { s ->
                            if (activeGenId != token) s
                            else s.copy(
                                modelThreadId = threadId,
                                contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: s.contextWindow,
                                contextUsed = agent.contextUsed,
                            )
                        }
                    }
                    generateReply(threadId ?: -1L, replyId, userMsg.text, userMsg.imagePath, extra, token)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (activeGenId == token) publishError(replyId, t.message ?: "unknown error", token)
            } finally {
                if (activeGenId == token) {
                    genJob = null
                    _ui.update { it.copy(generating = false) }
                    updateContextFromAgent()
                    refreshThreads()
                }
            }
        }
        genJob = job
        job.start()
    }

    /**
     * Streams [prompt] into [replyId] and updates its live activity, stats and
     * the context meter. Must be called while holding [conversationLock].
     */
    private suspend fun generateReply(
        threadId: Long,
        replyId: Long,
        prompt: String,
        image: String?,
        extraContext: String,
        token: Long,
    ) {
        val started = SystemClock.elapsedRealtime()
        val baseUsed = agent.contextUsed
        val window = agent.contextWindow.coerceAtLeast(1)
        startTicker(replyId, token)

        val sb = StringBuilder()
        val thinkSb = StringBuilder()
        val tools = ArrayList<ToolActivityUi>()
        var thinkingActive = false
        var thinkingBlockStarted = false
        var answerBreakPending = false
        var lastPublish = 0L
        var finalized = false

        fun trimTrailingWhitespace(sb: StringBuilder) {
            while (sb.isNotEmpty() && sb.last().isWhitespace()) sb.setLength(sb.length - 1)
        }

        fun push(force: Boolean) {
            val now = SystemClock.uptimeMillis()
            if (!force && now - lastPublish < 50) return
            lastPublish = now
            val textNow = sb.toString()
            val thinkNow = thinkSb.toString()
            val toolsNow = tools.toList()
            val activeThink = thinkingActive
            updateMessage(replyId, token) { m ->
                m.copy(
                    text = textNow,
                    thinking = thinkNow,
                    thinkingStreaming = activeThink,
                    tools = toolsNow,
                    streaming = true,
                    activity = if (textNow.isEmpty()) null else "Generating…",
                )
            }
            val approxOut = estimateTokens(textNow.length + thinkNow.length)
            _ui.update { s ->
                if (activeGenId != token) s
                else s.copy(contextUsed = (baseUsed + approxOut).coerceIn(0, window))
            }
        }

        try {
            agent.stream(ChatRequest(prompt, image, extraContext)).collect { event ->
                if (activeGenId != token) throw CancellationException("superseded")
                when (event) {
                    is StreamEvent.Thinking -> {
                        if (!thinkingActive) {
                            thinkingActive = true
                            thinkingBlockStarted = false
                        }
                        if (!thinkingBlockStarted) {
                            val leadTrimmed = event.delta.trimStart()
                            if (leadTrimmed.isNotEmpty()) {
                                if (thinkSb.isNotEmpty()) {
                                    trimTrailingWhitespace(thinkSb)
                                    thinkSb.append("\n\n")
                                }
                                thinkSb.append(leadTrimmed)
                                thinkingBlockStarted = true
                            }
                        } else {
                            thinkSb.append(event.delta)
                        }
                        if (sb.isNotBlank()) answerBreakPending = true
                        push(force = false)
                    }
                    is StreamEvent.ThinkingRecovered -> {
                        val moved = event.answer
                        if (moved.isNotEmpty()) {
                            val cut = if (sb.endsWith(moved)) moved.length else sb.length
                            sb.setLength(sb.length - cut)
                            if (thinkSb.isNotEmpty()) {
                                trimTrailingWhitespace(thinkSb)
                                thinkSb.append("\n\n")
                            }
                            thinkSb.append(moved)
                            thinkingBlockStarted = true
                        } else {
                            thinkingBlockStarted = false
                        }
                        if (sb.isNotBlank()) answerBreakPending = true
                        thinkingActive = true
                    }
                    StreamEvent.ThinkingFinished -> {
                        thinkingActive = false
                        thinkingBlockStarted = false
                        if (sb.isNotBlank()) answerBreakPending = true
                        push(force = true)
                    }
                    is StreamEvent.Answer -> {
                        if (event.delta.isNotEmpty()) {
                            thinkingActive = false
                            if (answerBreakPending) {
                                answerBreakPending = false
                                if (sb.isNotBlank()) {
                                    trimTrailingWhitespace(sb)
                                    sb.append("\n\n")
                                }
                                sb.append(event.delta.trimStart())
                            } else {
                                sb.append(event.delta)
                            }
                            push(force = false)
                        }
                    }
                    is StreamEvent.ToolStarted -> {
                        val labels = ToolLabelCatalog.labels(event.toolName)
                        tools += ToolActivityUi(
                            id = event.id,
                            progressLabel = labels.progress,
                            doneLabel = labels.done,
                            failedLabel = labels.failed,
                        )
                        if (sb.isNotBlank()) answerBreakPending = true
                        push(force = true)
                    }
                    is StreamEvent.ToolFinished -> {
                        val idx = tools.indexOfFirst { it.id == event.id }
                        if (idx >= 0) {
                            tools[idx] = tools[idx].copy(
                                state = if (event.failed) ToolActivityState.Failed else ToolActivityState.Done,
                            )
                        }
                        if (sb.isNotBlank()) answerBreakPending = true
                        push(force = true)
                    }
                }
            }
            if (stopGenId == token) {
                finalized = true
                finishStopped(threadId, replyId, sb.toString(), thinkSb.toString(), token, started)
                return
            }
            finalized = true
            // Finish under NonCancellable: a Stop arriving while the final reply
            // is being persisted must not leave the bubble spinning or save the
            // reply twice.
            withContext(NonCancellable) {
                val answer = sb.toString()
                val thinking = thinkSb.toString().trim()
                val finalText = answer.ifBlank { "(no response)" }
                val duration = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1)
                val usage = agent.lastUsage
                val outputTokens = usage?.outputTokens?.takeIf { it > 0 } ?: estimateTokens(finalText.length)
                val inputTokens = usage?.inputTokens ?: 0
                val tps = outputTokens * 1000f / duration
                val stats = MessageStats(inputTokens, outputTokens, duration, tps)
                val persistedId = persistAssistant(threadId, finalText, thinking, stats)
                refreshThreads()
                if (activeGenId == token) {
                    updateMessage(replyId, token) {
                        it.copy(
                            text = finalText,
                            thinking = thinking,
                            thinkingStreaming = false,
                            tools = it.tools.map { tool ->
                                if (tool.state == ToolActivityState.Running) {
                                    tool.copy(state = ToolActivityState.Done)
                                } else tool
                            },
                            streaming = false,
                            activity = null,
                            timestamp = System.currentTimeMillis(),
                            inputTokens = inputTokens,
                            outputTokens = outputTokens,
                            durationMs = duration,
                            tokensPerSec = tps,
                            dbId = persistedId,
                        )
                    }
                    updateContextFromAgent()
                    if (settings.get().speakReplies && finalText != "(no response)" && stopGenId != token) {
                        speaker.speak(finalText, replyId.toString())
                    }
                }
            }
        } catch (e: CancellationException) {
            if (!finalized) finishStopped(threadId, replyId, sb.toString(), thinkSb.toString(), token, started)
            throw e
        } catch (t: Throwable) {
            if (activeGenId == token) publishError(replyId, t.message ?: "generation failed", token)
        } finally {
            tickerJob?.cancel()
            tickerJob = null
        }
    }

    /**
     * Records whatever was generated before Stop (or a screen/navigation
     * cancellation). Runs entirely under [NonCancellable] because the calling
     * job is already cancelled, so the partial reply is still saved and the UI
     * message is still marked as stopped instead of spinning forever.
     */
    private suspend fun finishStopped(
        threadId: Long,
        replyId: Long,
        generated: String,
        thinking: String,
        token: Long,
        started: Long,
    ) = withContext(NonCancellable) {
        val partial = generated.trim()
        val thought = thinking.trim()
        val duration = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1)
        // Give the backend a brief moment to publish usage after native stop.
        delay(120)
        val usage = agent.lastUsage
        val outputTokens = usage?.outputTokens?.takeIf { it > 0 } ?: estimateTokens(partial.length)
        val inputTokens = usage?.inputTokens ?: 0
        val tps = outputTokens * 1000f / duration
        val stats = MessageStats(inputTokens, outputTokens, duration, tps)
        if (partial.isNotEmpty()) {
            val persistedId = persistAssistant(threadId, partial, thought, stats)
            refreshThreads()
            if (activeGenId == token) {
                updateMessage(replyId, token) {
                    it.copy(
                        text = partial,
                        thinking = thought,
                        thinkingStreaming = false,
                        tools = it.tools.map { tool ->
                            if (tool.state == ToolActivityState.Running) tool.copy(state = ToolActivityState.Done) else tool
                        },
                        streaming = false,
                        activity = null,
                        timestamp = System.currentTimeMillis(),
                        inputTokens = inputTokens,
                        outputTokens = outputTokens,
                        durationMs = duration,
                        tokensPerSec = tps,
                        dbId = persistedId,
                    )
                }
            }
        } else if (activeGenId == token) {
            updateMessage(replyId, token) {
                it.copy(
                    text = "(stopped)",
                    thinking = thought,
                    thinkingStreaming = false,
                    tools = it.tools.map { tool ->
                        if (tool.state == ToolActivityState.Running) tool.copy(state = ToolActivityState.Done) else tool
                    },
                    streaming = false,
                    activity = null,
                    timestamp = System.currentTimeMillis(),
                )
            }
        }
        if (activeGenId == token) updateContextFromAgent()
    }

    private fun startTicker(replyId: Long, token: Long) {
        tickerJob?.cancel()
        tickerJob = viewModelScope.launch {
            val stages = listOf("Thinking…", "Analyzing…", "Processing…", "Building…", "Generating…")
            var idx = 0
            while (isActive && activeGenId == token) {
                delay(1000)
                if (activeGenId != token) break
                val msg = _ui.value.messages.firstOrNull { it.id == replyId } ?: break
                if (!msg.streaming || msg.text.isNotEmpty() || msg.thinking.isNotEmpty() || msg.tools.isNotEmpty()) break
                idx = (idx + 1).coerceAtMost(stages.lastIndex)
                updateMessage(replyId, token) { m ->
                    if (m.streaming && m.text.isEmpty() && m.thinking.isEmpty() && m.tools.isEmpty()) {
                        m.copy(activity = stages[idx])
                    } else m
                }
            }
        }
    }

    private data class MessageStats(
        val inputTokens: Int,
        val outputTokens: Int,
        val durationMs: Long,
        val tokensPerSec: Float,
    )

    /**
     * Persists an assistant reply with its stats. Non-cancellable so a Stop
     * racing with persistence can never insert the same reply twice or abort
     * halfway.
     */
    private suspend fun persistAssistant(threadId: Long, text: String, thinking: String, stats: MessageStats): Long? =
        withContext(NonCancellable + Dispatchers.IO) {
            if (threadId <= 0L) return@withContext null
            runCatching {
                val now = System.currentTimeMillis()
                val id = history.insertMessage(
                    MessageEntity(
                        threadId = threadId,
                        role = "agent",
                        text = text,
                        thinking = thinking,
                        createdAt = now,
                        inputTokens = stats.inputTokens,
                        outputTokens = stats.outputTokens,
                        durationMs = stats.durationMs,
                        tokensPerSec = stats.tokensPerSec,
                    )
                )
                history.touchThreadTime(threadId, now)
                id
            }.getOrNull()
        }

    private fun publishError(replyId: Long, message: String, token: Long) {
        updateMessage(replyId, token) {
            it.copy(
                text = "Error: $message",
                streaming = false,
                thinkingStreaming = false,
                tools = it.tools.map { tool ->
                    if (tool.state == ToolActivityState.Running) tool.copy(state = ToolActivityState.Failed) else tool
                },
                activity = null,
                timestamp = System.currentTimeMillis(),
            )
        }
    }

    private fun updateMessage(messageId: Long, token: Long, transform: (ChatMessage) -> ChatMessage) {
        _ui.update { s ->
            if (activeGenId != token) return@update s
            val idx = s.messages.indexOfFirst { it.id == messageId }
            if (idx < 0) return@update s
            val updated = transform(s.messages[idx])
            s.copy(messages = s.messages.toMutableList().also { it[idx] = updated })
        }
    }

    /** Stops generation immediately with a single tap. */
    fun stop() {
        speaker.stop()
        tickerJob?.cancel()
        tickerJob = null
        val job = genJob ?: return
        stopGenId = activeGenId
        // Wake the native engine first (never waits on locks).
        agent.stopGeneration()
        job.cancel()
    }

    fun newChat() {
        speaker.stop()
        cancelGeneration()
        val oldJob = genJob
        genJob = null
        activeGenId = 0
        val seq = ++navSeq
        settings.update(lastThreadId = -1L)
        currentTitle = null
        _ui.update { s ->
            s.copy(
                messages = emptyList(),
                generating = false,
                activeThreadId = null,
                modelThreadId = null,
                pendingImage = null,
                screen = Screen.Chat,
                contextUsed = 0,
                error = null,
            )
        }
        navJob = viewModelScope.launch {
            oldJob?.join()
            if (seq != navSeq) return@launch
            conversationLock.withLock {
                // If the user already sent something (or opened a thread) while
                // this reset was queued, leave the newer conversation alone.
                if (seq != navSeq || _ui.value.generating || _ui.value.activeThreadId != null) return@withLock
                runCatching { agent.resetConversation() }
                backendThreadId = null
                _ui.update { s ->
                    if (seq != navSeq) s else s.copy(
                        modelThreadId = null,
                        contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: s.contextWindow,
                        contextUsed = 0,
                    )
                }
            }
            refreshThreads()
        }
    }

    fun openThread(id: Long) {
        val state = _ui.value
        if (id == state.activeThreadId && id == backendThreadId && !state.generating) {
            _ui.update { it.copy(screen = Screen.Chat) }
            return
        }
        speaker.stop()
        cancelGeneration()
        val oldJob = genJob
        genJob = null
        activeGenId = 0
        val seq = ++navSeq
        navJob = viewModelScope.launch {
            oldJob?.join()
            val rows = withContext(Dispatchers.IO) { history.messagesFor(id) }
            val title = withContext(Dispatchers.IO) { history.listThreads().firstOrNull { it.id == id }?.title }
            if (seq != navSeq) return@launch
            if (rows.isEmpty() && title == null) return@launch
            currentTitle = title
            nextId = ((rows.maxOfOrNull { it.id } ?: 0L) + 1L).coerceAtLeast(1L)
            _ui.update { s ->
                if (seq != navSeq) s else s.copy(
                    messages = rows.map { it.toChatMessage() },
                    activeThreadId = id,
                    modelThreadId = if (backendThreadId == id) id else null,
                    generating = false,
                    pendingImage = null,
                    screen = Screen.Chat,
                    error = null,
                )
            }
            settings.update(lastThreadId = id)
            val turns = rows.mapNotNull { it.toBackendTurn() }
            conversationLock.withLock {
                if (seq != navSeq) return@withLock
                if (backendThreadId == id || _ui.value.generating) return@withLock
                runCatching { agent.hydrate(turns) }
                backendThreadId = id
                if (seq == navSeq) {
                    _ui.update { s ->
                        if (seq != navSeq) s else s.copy(
                            modelThreadId = id,
                            contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: s.contextWindow,
                            contextUsed = agent.contextUsed,
                        )
                    }
                }
            }
        }
    }

    fun deleteThread(id: Long) {
        val state = _ui.value
        val isActive = state.activeThreadId == id || backendThreadId == id
        if (isActive) {
            speaker.stop()
            cancelGeneration()
            val oldJob = genJob
            genJob = null
            activeGenId = 0
            val seq = ++navSeq
            settings.update(lastThreadId = -1L)
            currentTitle = null
            _ui.update { s ->
                s.copy(
                    messages = emptyList(),
                    activeThreadId = null,
                    modelThreadId = null,
                    generating = false,
                    contextUsed = 0,
                )
            }
            viewModelScope.launch {
                oldJob?.join()
                conversationLock.withLock {
                    if (seq == navSeq && !_ui.value.generating && _ui.value.activeThreadId == null) {
                        runCatching { agent.resetConversation() }
                        backendThreadId = null
                    }
                }
                withContext(Dispatchers.IO) {
                    history.deleteMessagesFor(id)
                    history.deleteThread(id)
                }
                refreshThreads()
            }
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                history.deleteMessagesFor(id)
                history.deleteThread(id)
                if (settings.get().lastThreadId == id) settings.update(lastThreadId = -1L)
                refreshThreads()
            }
        }
    }

    /**
     * Loads saved threads and reopens the last conversation if the user had one,
     * hydrating the model so it can be continued right where they left off.
     */
    private fun restoreLastThread() {
        val seq = navSeq
        navJob = viewModelScope.launch {
            val rows = withContext(Dispatchers.IO) { history.listThreads() }
            if (seq != navSeq) return@launch
            _ui.update { s -> s.copy(threads = rows.map { ThreadUi(it.id, it.title, it.updatedAt) }) }
            val lastId = settings.get().lastThreadId
            val target = rows.firstOrNull { it.id == lastId } ?: return@launch
            val msgs = withContext(Dispatchers.IO) { history.messagesFor(target.id) }
            if (seq != navSeq) return@launch
            if (msgs.isEmpty()) return@launch
            if (_ui.value.activeThreadId != null || _ui.value.generating) return@launch
            currentTitle = target.title
            nextId = ((msgs.maxOfOrNull { it.id } ?: 0L) + 1L).coerceAtLeast(1L)
            _ui.update { s ->
                if (seq != navSeq || s.activeThreadId != null || s.generating) s else s.copy(
                    messages = msgs.map { it.toChatMessage() },
                    activeThreadId = target.id,
                    modelThreadId = if (backendThreadId == target.id) target.id else null,
                    screen = Screen.Chat,
                )
            }
            val turns = msgs.mapNotNull { it.toBackendTurn() }
            conversationLock.withLock {
                if (seq != navSeq) return@withLock
                if (_ui.value.activeThreadId != target.id || _ui.value.generating) return@withLock
                if (backendThreadId == target.id) return@withLock
                runCatching { agent.hydrate(turns) }
                backendThreadId = target.id
                _ui.update { s ->
                    if (seq != navSeq || s.activeThreadId != target.id) s else s.copy(
                        modelThreadId = target.id,
                        contextWindow = agent.contextWindow.takeIf { w -> w > 0 } ?: s.contextWindow,
                        contextUsed = agent.contextUsed,
                    )
                }
            }
        }
    }

    private fun refreshThreads() {
        viewModelScope.launch(Dispatchers.IO) {
            val rows = history.listThreads()
            _ui.update { s -> s.copy(threads = rows.map { ThreadUi(it.id, it.title, it.updatedAt) }) }
        }
    }

    private fun MessageEntity.toChatMessage(): ChatMessage {
        val isUser = role == "user"
        val parsed = if (isUser) ParsedOutput("", text) else ModelOutput.split(text)
        val storedThinking = thinking.trim()
        val mergedThinking = when {
            isUser -> ""
            storedThinking.isEmpty() -> parsed.thinking
            parsed.thinking.isEmpty() || parsed.thinking == storedThinking -> storedThinking
            else -> storedThinking + "\n\n" + parsed.thinking
        }
        return ChatMessage(
            id = id,
            role = if (isUser) Role.User else Role.Agent,
            text = parsed.visible,
            thinking = mergedThinking,
            imagePath = imagePath,
            timestamp = createdAt,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            durationMs = durationMs,
            tokensPerSec = tokensPerSec,
            dbId = id,
        )
    }

    /** Backend history gets only visible answer text, never legacy think/tool markup. */
    private fun MessageEntity.toBackendTurn(): ChatTurn? {
        val visible = if (role == "user") text else ModelOutput.split(text).visible
        if (visible.isBlank()) return null
        return ChatTurn(if (role == "user") "user" else "assistant", visible)
    }

    private fun ChatMessage.toTurn(): ChatTurn? {
        if (streaming || text.isBlank()) return null
        return ChatTurn(if (role == Role.User) "user" else "assistant", text)
    }

    private fun estimateTokens(chars: Int): Int = if (chars <= 0) 0 else (chars + 3) / 4

    // ---- Notes ------------------------------------------------------------

    fun loadNotes() = viewModelScope.launch(Dispatchers.IO) {
        val rows = notes.listAll()
        _ui.update { s -> s.copy(notes = rows.map { NoteUi(it.id, it.text, it.createdAt) }) }
    }

    fun deleteNote(id: Long) = viewModelScope.launch(Dispatchers.IO) {
        notes.deleteById(id)
        loadNotes()
    }

    // ---- Settings ---------------------------------------------------------

    fun loadSettings() {
        val previous = settingsJob
        previous?.cancel()
        settingsJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val snap = settings.get()
                val models = store.list()
                val active = store.resolveActive(snap.activeModelId, snap.modelFormat)
                var effective = snap
                if (active != null && (snap.activeModelId != active.id || snap.modelFormat != active.format)) {
                    settings.update(activeModelId = active.id, modelFormat = active.format)
                    effective = snap.copy(activeModelId = active.id, modelFormat = active.format)
                }
                val limits = active?.let { ModelLimits.forFile(it.format, store.fileFor(it)) }
                    ?: ModelLimits.Default
                val memoryCount = runCatching { memory.count() }.getOrDefault(0)
                limits to buildSettingsUi(limits, effective, models, active, memoryCount = memoryCount)
            }
            modelLimits = loaded.first
            _ui.update { it.copy(settings = loaded.second) }
        }
    }

    fun saveSettings(temperature: Float, topK: Int, topP: Float, prompt: String, contextSize: Int) {
        val previous = settings.get()
        val clampedContext = modelLimits.clamp(contextSize)
        settings.update(
            temperature = temperature,
            topK = topK,
            topP = topP,
            customPrompt = prompt.ifBlank { null },
            contextSize = clampedContext,
        )
        val contextChanged = modelLimits.clamp(previous.contextSize) != clampedContext
        val phase = _ui.value.phase
        if (contextChanged && (phase == Phase.Ready || phase == Phase.Loading)) {
            // Context size is fixed when the engine initialises: reload the active model.
            startModelJob { reloadModel() }
        } else {
            viewModelScope.launch {
                try {
                    conversationLock.withLock { agent.applySettings() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Keep the current conversation if re-applying settings failed.
                }
            }
        }
        loadSettings()
    }

    fun restorePrompt() {
        settings.clearPromptOverride()
        loadSettings()
    }

    fun clearHistory() {
        newChat()
        viewModelScope.launch(Dispatchers.IO) {
            history.clearMessages()
            history.clearThreads()
            refreshThreads()
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as AgentApp
                ChatViewModel(
                    agent = app.container.agent,
                    store = app.container.modelStore,
                    downloader = app.container.modelDownloader,
                    settings = app.container.settingsStore,
                    history = app.container.historyDao,
                    notes = app.container.noteDao,
                    memory = app.container.memory,
                    context = app,
                )
            }
        }
    }
}
