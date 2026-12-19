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
import com.fahad.offlineagent.data.ModelStore
import com.fahad.offlineagent.data.NoteDao
import com.fahad.offlineagent.data.SettingsStore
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
data class ModelSlotUi(
    val format: ModelFormat,
    val info: String,
    val bytes: Long,
    val installed: Boolean,
)

data class SettingsUi(
    val temperature: Float,
    val topK: Int,
    val topP: Float,
    val customPrompt: String?,
    /** Engine currently selected (also the one loaded when [ChatUiState.phase] is Ready). */
    val format: ModelFormat,
    /** Installed state / size for every engine slot. */
    val slots: List<ModelSlotUi>,
    val modelInfo: String,
    val modelBytes: Long,
    val theme: ThemeMode,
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

    private val _ui = MutableStateFlow(ChatUiState(settings = buildSettingsUi()))
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    private var genJob: Job? = null
    private var modelJob: Job? = null
    private var nextId = 0L
    private var currentTitle: String? = null

    init {
        val preferred = settings.get().modelFormat
        val installed = if (store.isInstalled(preferred)) preferred
        else ModelFormat.entries.firstOrNull { it != preferred && store.isInstalled(it) }
        if (installed != null) {
            if (installed != preferred) {
                settings.update(modelFormat = installed)
                _ui.update { it.copy(settings = buildSettingsUi()) }
            }
            loadEngine()
        } else {
            _ui.update { it.copy(phase = Phase.NeedsModel) }
        }
        loadSettings()
    }

    private fun buildSettingsUi(): SettingsUi {
        val s = settings.get()
        val format = s.modelFormat
        val slots = ModelFormat.entries.map { f ->
            ModelSlotUi(
                format = f,
                info = store.humanSize(f),
                bytes = store.modelSizeBytes(f),
                installed = store.isInstalled(f),
            )
        }
        return SettingsUi(
            temperature = s.temperature,
            topK = s.topK,
            topP = s.topP,
            customPrompt = s.customPrompt,
            format = format,
            slots = slots,
            modelInfo = store.humanSize(format),
            modelBytes = store.modelSizeBytes(format),
            theme = settings.theme.value,
        )
    }

    fun loadEngine() {
        _ui.update { it.copy(phase = Phase.Loading, error = null) }
        viewModelScope.launch {
            runCatching { agent.initialize() }
                .onSuccess {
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
                }
                .onFailure { e -> _ui.update { it.copy(phase = Phase.Error, error = e.message) } }
        }
    }

    // ---- Model management -------------------------------------------------

    /** Switches the active engine; loads it if installed, otherwise asks for a file. */
    fun selectModelFormat(format: ModelFormat) {
        val current = settings.get().modelFormat
        if (format == current && _ui.value.phase == Phase.Ready) return

        modelJob?.cancel()
        genJob?.cancel()
        settings.update(modelFormat = format)
        _ui.update {
            it.copy(
                settings = it.settings?.copy(
                    format = format,
                    modelInfo = store.humanSize(format),
                    modelBytes = store.modelSizeBytes(format),
                ),
                notice = null,
                error = null,
            )
        }

        if (store.isInstalled(format)) {
            viewModelScope.launch { reloadModel() }
        } else {
            if (_ui.value.phase == Phase.Ready) {
                _ui.update { it.copy(phase = Phase.Loading, modelBusy = ModelBusy.Idle, modelProgress = null) }
            }
            viewModelScope.launch {
                genJob?.cancelAndJoin()
                agent.close()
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
    }

    /** Error screen escape hatch: switch to the other engine slot. */
    fun selectOtherFormat() {
        val current = settings.get().modelFormat
        val other = ModelFormat.entries.firstOrNull { it != current } ?: return
        selectModelFormat(other)
    }

    fun importModel(uri: Uri) {
        modelJob?.cancel()
        genJob?.cancel()
        _ui.update { it.copy(modelBusy = ModelBusy.Importing, modelProgress = 0f, error = null, notice = null) }
        modelJob = viewModelScope.launch {
            runCatching {
                val format = withContext(Dispatchers.IO) { store.detectFormat(uri) }
                store.importFrom(uri, format) { p -> _ui.update { s -> s.copy(modelProgress = p) } }
                currentCoroutineContext().ensureActive()
                settings.update(modelFormat = format)
                reloadModel()
            }.onFailure { e ->
                if (e is CancellationException) throw e
                _ui.update {
                    it.copy(modelBusy = ModelBusy.Idle, modelProgress = null, error = e.message)
                }
            }
        }
    }

    fun downloadModel(url: String, format: ModelFormat) {
        modelJob?.cancel()
        genJob?.cancel()
        _ui.update { it.copy(modelBusy = ModelBusy.Downloading, modelProgress = 0f, error = null, notice = null) }
        modelJob = viewModelScope.launch {
            runCatching {
                downloader.download(url, format) { p -> _ui.update { s -> s.copy(modelProgress = p) } }
                currentCoroutineContext().ensureActive()
                settings.update(modelFormat = format)
                _ui.update { it.copy(modelBusy = ModelBusy.Loading, modelProgress = null) }
                reloadModel()
            }.onFailure { e ->
                if (e is CancellationException) throw e
                _ui.update {
                    it.copy(modelBusy = ModelBusy.Idle, modelProgress = null, error = e.message)
                }
            }
        }
    }

    fun cancelModelTask() {
        modelJob?.cancel()
        _ui.update { it.copy(modelBusy = ModelBusy.Idle, modelProgress = null) }
    }

    private suspend fun reloadModel() {
        genJob?.cancelAndJoin()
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
        val result = runCatching { agent.reload() }
        currentCoroutineContext().ensureActive()
        result
            .onSuccess {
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
            }
            .onFailure { e ->
                _ui.update {
                    it.copy(
                        phase = Phase.Error,
                        modelBusy = ModelBusy.Idle,
                        modelProgress = null,
                        error = e.message,
                        generating = false,
                    )
                }
            }
    }

    fun deleteModel() = removeCurrentModel()

    /** Error screen escape hatch: drop the broken file and pick another model. */
    fun removeBrokenModel() = removeCurrentModel()

    private fun removeCurrentModel() {
        val oldModelJob = modelJob
        oldModelJob?.cancel()
        genJob?.cancel()
        val format = settings.get().modelFormat
        val next = ModelFormat.entries.firstOrNull { it != format && store.isInstalled(it) }
        _ui.update { it.copy(modelBusy = ModelBusy.Loading, modelProgress = null, error = null, notice = null) }
        viewModelScope.launch {
            genJob?.cancelAndJoin()
            oldModelJob?.join()
            agent.close()
            withContext(Dispatchers.IO) { store.delete(format) }
            if (next != null) {
                settings.update(modelFormat = next)
                reloadModel()
            } else {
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

    fun loadSettings() = viewModelScope.launch(Dispatchers.IO) {
        val ui = buildSettingsUi()
        _ui.update { it.copy(settings = ui) }
    }

    fun saveSettings(temperature: Float, topK: Int, topP: Float, prompt: String) {
        settings.update(temperature = temperature, topK = topK, topP = topP, customPrompt = prompt.ifBlank { null })
        viewModelScope.launch { agent.applySettings() }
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
