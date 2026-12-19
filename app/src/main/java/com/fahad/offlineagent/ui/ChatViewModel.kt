package com.fahad.offlineagent.ui

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.fahad.offlineagent.AgentApp
import com.fahad.offlineagent.agent.AgentEngine
import com.fahad.offlineagent.data.HistoryDao
import com.fahad.offlineagent.data.MessageEntity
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Role { User, Agent }
enum class Phase { NeedsModel, Loading, Ready, Error }
enum class Screen { Chat, Notes, Settings }
enum class ModelBusy { Idle, Downloading, Importing, Loading }

@Immutable
data class ChatMessage(val id: Long, val role: Role, val text: String, val streaming: Boolean = false)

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

data class SettingsUi(
    val temperature: Float,
    val topK: Int,
    val topP: Float,
    val customPrompt: String?,
    /** Engine of the active model (or the preferred one when none is added yet). */
    val format: ModelFormat,
    /** Previously added models, newest first. */
    val models: List<ModelItemUi>,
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
)

@Immutable
data class ChatUiState(
    val phase: Phase = Phase.Loading,
    val screen: Screen = Screen.Chat,
    val messages: List<ChatMessage> = emptyList(),
    val threads: List<ThreadUi> = emptyList(),
    val activeThreadId: Long? = null,
    /** Thread attached to the live model conversation; others are read-only. */
    val modelThreadId: Long? = null,
    val generating: Boolean = false,
    val modelProgress: Float? = null,
    val error: String? = null,
    val notes: List<NoteUi> = emptyList(),
    val settings: SettingsUi? = null,
    val modelBusy: ModelBusy = ModelBusy.Idle,
    val notice: String? = null,
)

class ChatViewModel(
    private val agent: AgentEngine,
    private val store: ModelStore,
    private val downloader: ModelDownloader,
    private val settings: SettingsStore,
    private val history: HistoryDao,
    private val notes: NoteDao,
) : ViewModel() {

    @Volatile
    private var modelLimits: ModelLimits = ModelLimits.Default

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
            ),
        )
    )
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    private var genJob: Job? = null
    private var modelJob: Job? = null
    private var settingsJob: Job? = null
    private var nextId = 0L
    private var currentTitle: String? = null

    init {
        val active = initialActive
        if (active != null) {
            if (initialSnapshot.activeModelId != active.id || initialSnapshot.modelFormat != active.format) {
                settings.update(activeModelId = active.id, modelFormat = active.format)
            }
            loadEngine()
        }
        loadSettings()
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

    private fun activeModelInfo(active: StoredModel?): String =
        active?.let { "${ModelStore.humanSize(it.sizeBytes)} · ${it.name}" } ?: "No model installed"

    private fun buildSettingsUi(
        limits: ModelLimits = modelLimits,
        s: SettingsStore.Snapshot = settings.get(),
        models: List<StoredModel> = store.list(),
        active: StoredModel? = store.resolveActive(s.activeModelId, s.modelFormat),
    ): SettingsUi = SettingsUi(
        temperature = s.temperature,
        topK = s.topK,
        topP = s.topP,
        customPrompt = s.customPrompt,
        format = active?.format ?: s.modelFormat,
        models = buildModelItems(models, active),
        modelInfo = activeModelInfo(active),
        modelBytes = active?.sizeBytes ?: 0L,
        theme = settings.theme.value,
        contextSize = limits.clamp(s.contextSize),
        contextMin = limits.min,
        contextMax = limits.max,
        contextStep = limits.step,
        contextAdjustable = limits.adjustable,
    )

    /** Updates the model parts of the settings UI immediately after a selection/import. */
    private fun applyActiveModelUi(active: StoredModel?, models: List<StoredModel> = store.list()) {
        _ui.update { state ->
            val s = state.settings ?: return@update state
            state.copy(
                settings = s.copy(
                    format = active?.format ?: s.format,
                    models = buildModelItems(models, active),
                    modelInfo = activeModelInfo(active),
                    modelBytes = active?.sizeBytes ?: 0L,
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
                agent.initialize()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                t
            }
            currentCoroutineContext().ensureActive()
            if (failure == null) {
                _ui.update {
                    it.copy(
                        phase = Phase.Ready,
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        generating = false,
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

        settings.update(activeModelId = model.id, modelFormat = model.format)
        applyActiveModelUi(model)
        _ui.update { it.copy(notice = null, error = null) }
        startModelJob { reloadModel() }
        loadSettings()
    }

    /**
     * Error escape hatch: close whatever failed and open the model picker
     * (added models list + file chooser) instead of blindly switching to the
     * other engine.
     */
    fun chooseAnotherModel() {
        val g = genJob
        genJob = null
        g?.cancel()
        _ui.update {
            it.copy(
                phase = Phase.Loading,
                modelBusy = ModelBusy.Loading,
                modelProgress = null,
                generating = false,
                error = null,
                notice = null,
                screen = Screen.Chat,
            )
        }
        startModelJob {
            g?.cancelAndJoin()
            agent.close()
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
                )
            }
            loadSettings()
        }
    }

    fun importModel(uri: Uri) {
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
                _ui.update {
                    it.copy(
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        error = t.message ?: "Could not import the model",
                    )
                }
            }
        }
    }

    fun downloadModel(url: String, format: ModelFormat) {
        _ui.update { it.copy(modelBusy = ModelBusy.Downloading, modelProgress = 0f, error = null, notice = null) }
        startModelJob {
            try {
                val model = downloader.download(url, format) { p -> _ui.update { s -> s.copy(modelProgress = p) } }
                currentCoroutineContext().ensureActive()
                settings.update(activeModelId = model.id, modelFormat = model.format)
                applyActiveModelUi(model)
                loadSettings()
                reloadModel()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _ui.update {
                    it.copy(
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        error = t.message ?: "Could not download the model",
                    )
                }
            }
        }
    }

    fun cancelModelTask() {
        val job = modelJob ?: return
        modelJob = null
        job.cancel()
        _ui.update { it.copy(modelBusy = ModelBusy.Idle, modelProgress = null) }
        viewModelScope.launch {
            job.join()
            _ui.update { s ->
                if (modelJob != null || s.phase != Phase.Loading) s
                else if (agent.isLoaded) {
                    s.copy(phase = Phase.Ready, modelBusy = ModelBusy.Idle, modelProgress = null)
                } else {
                    s.copy(
                        phase = Phase.Error,
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        error = s.error ?: "Model loading cancelled",
                    )
                }
            }
        }
    }

    private suspend fun reloadModel() {
        val g = genJob
        genJob = null
        g?.cancelAndJoin()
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
            agent.reload()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            t
        }
        currentCoroutineContext().ensureActive()
        if (failure == null) {
            _ui.update {
                it.copy(
                    phase = Phase.Ready,
                    modelBusy = ModelBusy.Idle,
                    modelProgress = null,
                    notice = "Model ready",
                    messages = emptyList(),
                    activeThreadId = null,
                    modelThreadId = null,
                    generating = false,
                    error = null,
                )
            }
            loadSettings()
        } else {
            _ui.update {
                it.copy(
                    phase = Phase.Error,
                    modelBusy = ModelBusy.Idle,
                    modelProgress = null,
                    error = failure.message ?: "Could not load the model",
                    generating = false,
                )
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
        g?.cancel()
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
            agent.close()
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
                        notice = "Model deleted",
                        error = null,
                        settings = it.settings?.copy(
                            models = buildModelItems(all, null),
                            modelInfo = activeModelInfo(null),
                            modelBytes = 0L,
                        ),
                    )
                }
                loadSettings()
            }
        }
    }

    fun dismissNotice() = _ui.update { it.copy(notice = null, error = null) }

    // ---- Appearance -------------------------------------------------------

    fun setTheme(mode: ThemeMode) {
        settings.setTheme(mode)
        _ui.update { s -> s.copy(settings = s.settings?.copy(theme = mode)) }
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

    fun send(text: String) {
        val prompt = text.trim()
        val state = _ui.value
        if (prompt.isEmpty() || state.generating || state.phase != Phase.Ready) return
        if (state.activeThreadId != state.modelThreadId) return // older thread, read-only

        val replyId = nextId + 1
        _ui.update {
            it.copy(
                messages = it.messages +
                    ChatMessage(nextId, Role.User, prompt) +
                    ChatMessage(replyId, Role.Agent, "", streaming = true),
                generating = true,
                screen = Screen.Chat,
            )
        }
        nextId += 2

        genJob = viewModelScope.launch {
            val threadId = withContext(Dispatchers.IO) {
                var id = _ui.value.modelThreadId
                if (id == null) {
                    val now = System.currentTimeMillis()
                    val title = prompt.take(40).ifBlank { "New chat" }
                    id = history.insertThread(ThreadEntity(title = title, createdAt = now, updatedAt = now))
                    currentTitle = title
                    settings.update(lastThreadId = id)
                    _ui.update { s -> s.copy(modelThreadId = id, activeThreadId = id) }
                }
                history.insertMessage(
                    MessageEntity(threadId = id, role = "user", text = prompt, createdAt = System.currentTimeMillis())
                )
                history.touchThread(id, currentTitle ?: prompt.take(40), System.currentTimeMillis())
                id
            }

            val sb = StringBuilder()
            var lastPublish = 0L
            try {
                agent.stream(prompt).collect { chunk ->
                    sb.append(chunk)
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastPublish >= 50) {
                        lastPublish = now
                        publish(replyId, sb.toString(), streaming = true)
                    }
                }
                val finalText = sb.toString().ifBlank { "(no response)" }
                publish(replyId, finalText, streaming = false)
                persistAgentMessage(threadId, finalText)
            } catch (e: CancellationException) {
                val partial = sb.toString()
                if (partial.isNotBlank()) persistAgentMessage(threadId, partial)
                publish(replyId, partial.ifBlank { "(stopped)" }, streaming = false)
                throw e
            } catch (t: Throwable) {
                publish(replyId, "Error: ${t.message}", streaming = false)
            } finally {
                _ui.update { it.copy(generating = false) }
            }
        }
    }

    private fun persistAgentMessage(threadId: Long, text: String) = viewModelScope.launch(Dispatchers.IO) {
        history.insertMessage(MessageEntity(threadId = threadId, role = "agent", text = text, createdAt = System.currentTimeMillis()))
        history.touchThread(threadId, currentTitle ?: text.take(40), System.currentTimeMillis())
        refreshThreads()
    }

    fun stop() { genJob?.cancel() }

    fun newChat() {
        genJob?.cancel()
        viewModelScope.launch {
            genJob?.cancelAndJoin()
            agent.resetConversation()
            settings.update(lastThreadId = -1L)
            currentTitle = null
            _ui.update {
                it.copy(
                    messages = emptyList(),
                    generating = false,
                    activeThreadId = null,
                    modelThreadId = null,
                    screen = Screen.Chat,
                )
            }
            refreshThreads()
        }
    }

    fun openThread(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val rows = history.messagesFor(id)
            currentTitle = history.listThreads().firstOrNull { it.id == id }?.title
            val messages = rows.map {
                ChatMessage(
                    id = it.id,
                    role = if (it.role == "user") Role.User else Role.Agent,
                    text = it.text,
                )
            }
            _ui.update {
                it.copy(
                    messages = messages,
                    activeThreadId = id,
                    screen = Screen.Chat,
                )
            }
        }
    }

    fun deleteThread(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            history.deleteMessagesFor(id)
            history.deleteThread(id)
            if (settings.get().lastThreadId == id) settings.update(lastThreadId = -1L)
            val clearUi = _ui.value.activeThreadId == id || _ui.value.modelThreadId == id
            if (clearUi) {
                _ui.update { it.copy(messages = emptyList(), activeThreadId = null, modelThreadId = null) }
            }
            refreshThreads()
        }
    }

    /**
     * Loads the history list but deliberately does NOT reopen the last thread:
     * the model conversation starts empty on every launch, so a restored thread
     * would be read-only. Landing on a fresh chat matches assistant apps and
     * never silently loses context. Past threads stay one tap away in the drawer.
     */
    private fun restoreLastThread() = viewModelScope.launch(Dispatchers.IO) {
        val rows = history.listThreads()
        _ui.update { s -> s.copy(threads = rows.map { ThreadUi(it.id, it.title, it.updatedAt) }) }
    }

    private fun refreshThreads() = viewModelScope.launch(Dispatchers.IO) {
        val rows = history.listThreads()
        _ui.update { s -> s.copy(threads = rows.map { ThreadUi(it.id, it.title, it.updatedAt) }) }
    }

    private fun publish(id: Long, text: String, streaming: Boolean) = _ui.update { s ->
        val last = s.messages.lastOrNull()
        if (last == null || last.id != id) s
        else s.copy(messages = s.messages.dropLast(1) + last.copy(text = text, streaming = streaming))
    }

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
                limits to buildSettingsUi(limits, effective, models, active)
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
                    agent.applySettings()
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
        viewModelScope.launch(Dispatchers.IO) {
            history.clearMessages()
            history.clearThreads()
            refreshThreads()
        }
        newChat()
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
                )
            }
        }
    }
}
