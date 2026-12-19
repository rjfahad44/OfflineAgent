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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Thin wrapper around LiteRT-LM. Tool calls are executed automatically by the
 * library (default) and their results are fed back to the model before the
 * final answer streams out. The system prompt and sampling config come from
 * SettingsStore and can be changed from the settings screen at runtime.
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

    override suspend fun load() = withContext(Dispatchers.Default) {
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
            maxNumTokens = maxTokens,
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

    override suspend fun applySettings() = withContext(Dispatchers.Default) {
        val e = engine ?: return@withContext
        conversation?.close()
        conversation = null
        conversation = newConversation(e)
    }

    override fun stream(prompt: String): Flow<String> = flow {
        val conv = checkNotNull(conversation) { "Engine not initialized" }
        conv.sendMessageAsync(prompt).collect { emit(it.toString()) }
    }.flowOn(Dispatchers.Default)

    override suspend fun resetConversation() = withContext(Dispatchers.Default) {
        val e = engine ?: return@withContext
        conversation?.close()
        conversation = null
        conversation = newConversation(e)
    }

    override suspend fun close() = withContext(Dispatchers.Default) {
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine?.close() }
        engine = null
    }
}
