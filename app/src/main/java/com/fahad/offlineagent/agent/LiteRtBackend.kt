@file:OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)

package com.fahad.offlineagent.agent

import android.content.Context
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
 *
 * The backend also keeps the transcript in memory so the conversation can be
 * rebuilt (after a stop, an edit, a reopened saved chat or a settings change)
 * with `ConversationConfig.initialMessages` instead of losing context.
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
    @Volatile private var conversationOnline: Boolean? = null
    @Volatile private var caps: ModelCapabilities = ModelCapabilities.TextOnly

    /** Serialises conversation creation/replacement so a failed turn can recover cleanly. */
    private val conversationMutex = Mutex()

    @Volatile
    private var contextWindowTokens: Int = ModelLimits.DEFAULT_CONTEXT

    @Volatile
    private var usedTokens: Int = 0

    @Volatile
    private var latestUsage: TokenUsage? = null

    private val turnsLock = Any()
    private val turns = mutableListOf<ChatTurn>()

    private val activeEpoch = java.util.concurrent.atomic.AtomicLong(0)
    private val epochCounter = java.util.concurrent.atomic.AtomicLong(0)

    override val capabilities: ModelCapabilities get() = caps
    override val contextWindow: Int get() = contextWindowTokens
    override fun contextUsed(): Int = usedTokens
    override fun lastUsage(): TokenUsage? = latestUsage

    override suspend fun load() = withContext(Dispatchers.Default) {
        // Detect from the model itself before the engine starts, so image input
        // is only offered when the file actually has a vision encoder.
        val file = store.fileFor(model)
        caps = CapabilityDetector.liteRt(file)
        val limits = ModelLimits.forFile(model.format, file)
        val window = if (limits.adjustable) limits.clamp(settings.get().contextSize) else limits.max
        contextWindowTokens = window
        val e = try {
            createEngine(Backend.GPU(), limits)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            createEngine(Backend.CPU(), limits) // fallback if GPU unsupported
        }
        try {
            engine = e
            synchronized(turnsLock) { turns.clear() }
            usageReset()
            conversation = newConversation(e)
        } catch (t: Throwable) {
            runCatching { conversation?.close() }
            runCatching { e.close() }
            conversation = null
            engine = null
            throw t
        }
    }

    private fun createEngine(backend: Backend, limits: ModelLimits): Engine {
        val file = store.fileFor(model)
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

    private fun systemPrompt(online: Boolean): String =
        NetworkStatus.withStatus(settings.get().effectivePrompt(DEFAULT_SYSTEM_PROMPT), online)

    /** Turns that fit in ~60% of the context window, oldest dropped first. */
    private fun historySnapshot(): List<ChatTurn> {
        val all = synchronized(turnsLock) { turns.toList() }
        val budget = (contextWindowTokens * 0.60).toInt().coerceAtLeast(256)
        val kept = ArrayDeque<ChatTurn>()
        var used = 0
        for (turn in all.asReversed()) {
            val cost = TokenEstimator.estimateTurnTokens(turn.role, turn.text)
            if (used + cost > budget && kept.isNotEmpty()) break
            kept.addFirst(turn)
            used += cost
        }
        return kept.toList()
    }

    private fun newConversation(e: Engine): Conversation {
        val history = historySnapshot()
        val online = NetworkStatus.isOnline(appContext)
        val system = systemPrompt(online)
        val toolsList = listOf(tool(tools))
        val sampler = currentSampler()
        val created = if (history.isEmpty()) {
            e.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    tools = toolsList,
                    samplerConfig = sampler,
                )
            )
        } else {
            val initial = history.map { turn ->
                if (turn.role == "assistant" || turn.role == "agent") Message.model(turn.text)
                else Message.user(turn.text)
            }
            try {
                e.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(system),
                        initialMessages = initial,
                        tools = toolsList,
                        samplerConfig = sampler,
                    )
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // Some model builds reject pre-seeded messages; keep continuity by
                // putting a compact transcript into the system instruction instead.
                val transcript = buildString {
                    append(system.trim())
                    append("\n\nCONVERSATION SO FAR (continue this chat; refer back to it when relevant):\n")
                    for (turn in history) {
                        val who = if (turn.role == "assistant" || turn.role == "agent") "Assistant" else "User"
                        append(who).append(": ").append(turn.text.trim()).append('\n')
                    }
                }
                e.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(transcript),
                        tools = toolsList,
                        samplerConfig = sampler,
                    )
                )
            }
        }
        conversationOnline = online
        return created
    }

    override suspend fun applySettings() {
        replaceConversation()
    }

    override fun stream(request: ChatRequest): Flow<StreamEvent> {
        // Reset stats before collection starts so a very early Stop never reads
        // the previous turn's usage.
        latestUsage = null
        val epoch = epochCounter.incrementAndGet()
        activeEpoch.set(epoch)
        return flow {
        if (activeEpoch.get() != epoch) return@flow
        // Connectivity can change between messages; refresh the system prompt's
        // NETWORK status before every request rather than only at chat start.
        val onlineNow = NetworkStatus.isOnline(appContext)
        if (conversation != null && conversationOnline != onlineNow) {
            replaceConversation()
            if (activeEpoch.get() != epoch) return@flow
        }
        val conv = conversationOrCreate()
        if (activeEpoch.get() != epoch) return@flow
        val imagePath = request.imagePath?.takeIf { caps.vision }
        val mergedText = if (request.extraContext.isBlank()) {
            request.text
        } else {
            request.extraContext.trim() + "\n\n" + request.text
        }
        val contents = if (imagePath != null) {
            Contents.of(
                listOf(
                    Content.Text(mergedText),
                    Content.ImageFile(imagePath),
                )
            )
        } else {
            Contents.of(mergedText)
        }
        synchronized(turnsLock) { turns += ChatTurn("user", request.text) }
        val answer = StringBuilder()
        var answerBreakPending = false
        val parser = ModelStreamParser(
            stopMarkers = emptyList(),
            knownTools = GgufToolbox(tools).knownToolNames,
            stopOnToolCall = false,
        )
        fun trimAnswerWhitespace() {
            while (answer.isNotEmpty() && answer.last().isWhitespace()) answer.setLength(answer.length - 1)
        }

        fun handle(event: StreamEvent) {
            when (event) {
                is StreamEvent.Answer -> if (event.delta.isNotEmpty()) {
                    if (answerBreakPending) {
                        answerBreakPending = false
                        if (answer.isNotBlank()) {
                            trimAnswerWhitespace()
                            answer.append("\n\n")
                        }
                        answer.append(event.delta.trimStart())
                    } else {
                        answer.append(event.delta)
                    }
                }
                is StreamEvent.ThinkingRecovered -> {
                    val moved = event.answer
                    if (moved.isNotEmpty() && answer.endsWith(moved)) {
                        answer.setLength(answer.length - moved.length)
                    }
                    if (answer.isNotBlank()) answerBreakPending = true
                }
                is StreamEvent.ToolStarted, is StreamEvent.ToolFinished, StreamEvent.ThinkingFinished -> {
                    if (answer.isNotBlank()) answerBreakPending = true
                }
                else -> Unit
            }
        }
        try {
            conv.sendMessageAsync(contents).collect { message ->
                val chunk = message.toString()
                if (chunk.isNotEmpty()) {
                    for (event in parser.feed(chunk)) {
                        handle(event)
                        emit(event)
                    }
                }
            }
            for (event in parser.finish().events) {
                handle(event)
                emit(event)
            }
            val full = answer.toString()
            if (full.isNotBlank()) synchronized(turnsLock) { turns += ChatTurn("assistant", full) }
            if (activeEpoch.get() == epoch) updateUsage(conv)
        } catch (e: CancellationException) {
            val partial = answer.toString()
            if (partial.isNotBlank()) synchronized(turnsLock) { turns += ChatTurn("assistant", partial) }
            // The ViewModel asks the native engine to stop via cancelProcess();
            // make sure it is called even if the collector is cancelled directly.
            // Never touch the conversation if a newer request already took over
            // (a newer stream sets a new positive epoch; only -1 means stopped).
            val currentEpoch = activeEpoch.get()
            if (currentEpoch == epoch || currentEpoch == -1L) {
                runCatching { conv.cancelProcess() }
                runCatching { updateUsage(conv) }
            }
            throw e
        } catch (t: Throwable) {
            // A native error (for example a failed vision turn) leaves this
            // Conversation unusable: every later message would fail with
            // "Task failed with state". Drop it so the next message starts a
            // fresh conversation instead of bricking the chat.
            if (activeEpoch.get() == epoch) updateUsage(conv)
            withContext(NonCancellable) { invalidateConversation(conv) }
            throw friendlyError(t, hadImage = imagePath != null)
        } finally {
            activeEpoch.compareAndSet(epoch, 0)
        }
        }.flowOn(Dispatchers.Default)
    }

    private fun updateUsage(conv: Conversation) {
        val info = runCatching { conv.getBenchmarkInfo() }.getOrNull()
        val input = runCatching { info?.lastPrefillTokenCount ?: 0 }.getOrDefault(0).coerceAtLeast(0)
        val output = runCatching { info?.lastDecodeTokenCount ?: 0 }.getOrDefault(0).coerceAtLeast(0)
        if (input == 0 && output == 0) return
        latestUsage = TokenUsage(inputTokens = input, outputTokens = output)
        val window = contextWindowTokens.coerceAtLeast(1)
        val live = runCatching { conv.getTokenCount() }.getOrDefault(0)
        usedTokens = (if (live > 0) live else input + output).coerceIn(0, window)
    }

    override suspend fun hydrate(turns: List<ChatTurn>) {
        val clean = turns.mapNotNull { t ->
            val role = if (t.role == "assistant" || t.role == "agent") "assistant" else "user"
            t.text.trim().takeIf { it.isNotEmpty() }?.let { ChatTurn(role, it) }
        }
        synchronized(turnsLock) {
            this.turns.clear()
            this.turns.addAll(clean)
        }
        replaceConversation()
        usageReset()
        usedTokens = estimateHistoryTokens().coerceAtMost(contextWindowTokens.coerceAtLeast(1))
    }

    override suspend fun resetConversation() {
        synchronized(turnsLock) { turns.clear() }
        usageReset()
        replaceConversation()
    }

    override fun stopGeneration() {
        activeEpoch.set(-1)
        runCatching { conversation?.cancelProcess() }
    }

    override suspend fun close() {
        withContext(Dispatchers.Default) {
            val (conv, eng) = conversationMutex.withLock {
                val c = conversation
                val e = engine
                conversation = null
                conversationOnline = null
                engine = null
                c to e
            }
            runCatching { conv?.close() }
            runCatching { eng?.close() }
            synchronized(turnsLock) { turns.clear() }
            usageReset()
        }
    }

    private fun usageReset() {
        usedTokens = 0
        latestUsage = null
    }

    private fun estimateHistoryTokens(): Int {
        val all = synchronized(turnsLock) { turns.toList() }
        return all.sumOf { TokenEstimator.estimateTurnTokens(it.role, it.text) } +
            TokenEstimator.estimateTurnTokens("system", systemPrompt(NetworkStatus.isOnline(appContext)))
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

    /** Rebuilds the conversation with the latest system prompt, sampler and history. */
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
