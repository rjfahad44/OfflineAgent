package com.fahad.offlineagent.agent

import android.content.Context
import com.fahad.offlineagent.data.ModelFormat
import com.fahad.offlineagent.data.ModelLimits
import com.fahad.offlineagent.data.ModelStore
import com.fahad.offlineagent.data.SettingsStore
import com.fahad.offlineagent.data.StoredModel
import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Thin wrapper around LiteRT-LM. Tool calls are executed automatically by the
 * library (default) and their results are fed back to the model before the
 * final answer streams out. The system prompt and sampling config come from
 * SettingsStore and can be changed from the settings screen at runtime.
 *
 * Tools are registered for the whole conversation, so [AgentTools] guards every
 * action against the current user message: LiteRT-LM may *ask* to set an alarm,
 * but nothing happens unless the user actually asked for one.
 */
internal class LiteRtBackend(
    context: Context,
    private val store: ModelStore,
    private val tools: AgentTools,
    private val settings: SettingsStore,
    private val model: StoredModel,
) : ChatBackend {
    private val appContext = context.applicationContext
    @Volatile private var engine: Engine? = null
    @Volatile private var conversation: Conversation? = null
    @Volatile private var caps: ModelCapabilities = ModelCapabilities.TextOnly

    /** Serialises conversation creation/replacement so a failed turn can recover cleanly. */
    private val conversationMutex = Mutex()

    override val capabilities: ModelCapabilities get() = caps

    override suspend fun load() = withContext(Dispatchers.Default) {
        // Detect from the model itself before the engine starts, so image input
        // is only offered when the file actually has a vision encoder.
        caps = CapabilityDetector.liteRt(store.fileFor(model))
        val e = try {
            createEngine(Backend.GPU())
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            createEngine(Backend.CPU()) // fallback if GPU unsupported
        }
        try {
            engine = e
            conversation = newConversation(e)
        } catch (t: Throwable) {
            runCatching { conversation?.close() }
            runCatching { e.close() }
            conversation = null
            engine = null
            throw t
        }
    }

    private fun createEngine(backend: Backend): Engine {
        val file = store.fileFor(model)
        val limits = ModelLimits.forFile(model.format, file)
        val maxTokens = if (limits.adjustable) limits.clamp(settings.get().contextSize) else null
        val config = EngineConfig(
            modelPath = file.absolutePath,
            backend = backend,
            // Without an explicit visionBackend LiteRT-LM never loads its vision
            // executor, even when maxNumImages is set. The image is then resized
            // and fails at generation time with "Vision executor should not be
            // null", leaving the conversation unusable. Pass the same backend
            // the text model uses; load() retries on CPU if GPU init fails.
            visionBackend = if (caps.vision) backend else null,
            maxNumTokens = maxTokens,
            maxNumImages = if (caps.vision) 1 else null,
            cacheDir = appContext.cacheDir.path, // speeds up 2nd load
        )
        val e = Engine(config)
        try {
            e.initialize()
        } catch (t: Throwable) {
            e.close()
            throw t
        }
        return e
    }

    private fun currentSampler(): SamplerConfig {
        val s = settings.get()
        return SamplerConfig(topK = s.topK, topP = s.topP.toDouble(), temperature = s.temperature.toDouble())
    }

    private fun newConversation(e: Engine): Conversation = e.createConversation(
        ConversationConfig(
            systemInstruction = Contents.of(settings.get().effectivePrompt(DEFAULT_SYSTEM_PROMPT)),
            tools = listOf(tool(tools)),
            samplerConfig = currentSampler(),
        )
    )

    override suspend fun applySettings() {
        replaceConversation()
    }

    override fun stream(request: ChatRequest): Flow<String> = flow {
        val conv = conversationOrCreate()
        val imagePath = request.imagePath?.takeIf { caps.vision }
        val contents = if (imagePath != null) {
            Contents.of(
                listOf(
                    Content.Text(request.text),
                    Content.ImageFile(imagePath),
                )
            )
        } else {
            Contents.of(request.text)
        }
        try {
            conv.sendMessageAsync(contents).collect { emit(it.toString()) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // A native error (for example a failed vision turn) leaves this
            // Conversation unusable: every later message would fail with
            // "Task failed with state". Drop it so the next message starts a
            // fresh conversation instead of bricking the chat.
            withContext(NonCancellable) { invalidateConversation(conv) }
            throw friendlyError(t, hadImage = imagePath != null)
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun resetConversation() {
        replaceConversation()
    }

    override suspend fun close() {
        withContext(Dispatchers.Default) {
            val (conv, eng) = conversationMutex.withLock {
                val c = conversation
                val e = engine
                conversation = null
                engine = null
                c to e
            }
            runCatching { conv?.close() }
            runCatching { eng?.close() }
        }
    }

    /** Reuses the live conversation, or opens a new one after a failed turn. */
    private suspend fun conversationOrCreate(): Conversation = conversationMutex.withLock {
        val existing = conversation
        if (existing != null && existing.isAlive) return@withLock existing
        if (existing != null) {
            conversation = null
            runCatching { existing.close() }
        }
        val e = engine ?: error("Engine not initialized")
        newConversation(e).also { conversation = it }
    }

    /** Rebuilds the conversation with the latest system prompt and sampler. */
    private suspend fun replaceConversation(): Unit = withContext(Dispatchers.Default) {
        val e = engine ?: return@withContext
        val old = conversationMutex.withLock {
            val current = conversation
            conversation = null
            current
        }
        runCatching { old?.close() }
        val fresh = newConversation(e)
        conversationMutex.withLock {
            if (engine === e) conversation = fresh else runCatching { fresh.close() }
        }
    }

    private suspend fun invalidateConversation(conv: Conversation) {
        conversationMutex.withLock {
            if (conversation === conv) conversation = null
        }
        runCatching { conv.close() }
    }

    private fun friendlyError(t: Throwable, hadImage: Boolean): Throwable {
        if (!hadImage) return t
        val raw = t.message.orEmpty()
        val low = raw.lowercase()
        if (low.contains("vision") || low.contains("image") || low.contains("executor")) {
            return IllegalStateException(
                "The model could not process that image, so the chat was reset. " +
                    "You can keep chatting with text. Details: ${raw.take(200)}",
                t,
            )
        }
        return t
    }
}
