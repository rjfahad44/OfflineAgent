package com.fahad.offlineagent.agent

import android.os.ParcelFileDescriptor
import com.fahad.offlineagent.data.ModelFormat
import com.fahad.offlineagent.data.ModelLimits
import com.fahad.offlineagent.data.ModelStore
import com.fahad.offlineagent.data.SettingsStore
import com.fahad.offlineagent.data.StoredModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.nehuatl.llamacpp.LlamaContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.coroutineContext

/**
 * GGUF chat backend on top of llama.cpp via `llamacpp-kotlin` (prebuilt
 * arm64-v8a JNI, CPU inference). llama.cpp has no chat template rendering or
 * tool calling on the JNI side, so this class:
 *  - builds the conversation prompt for the model's chat family (Gemma, Llama 3,
 *    Phi, Mistral, ChatML) from GGUF metadata;
 *  - keeps the conversation history itself and sends the full prompt each turn
 *    (the native side reuses the KV cache for the common prefix);
 *  - runs a small JSON tool loop against [AgentTools] — but only when the user's
 *    message explicitly asks for an action;
 *  - feeds images through the multimodal projector (mmproj) when one is attached.
 */
internal class GgufBackend(
    private val store: ModelStore,
    private val tools: AgentTools,
    private val settings: SettingsStore,
    private val model: StoredModel,
) : ChatBackend {
    /** Serialises calls that use the native context pointer (completion/tokenize/release). */
    private val nativeMutex = Mutex()

    /** Guards the context pointer against stopCompletion() racing release(). */
    private val stateLock = ReentrantLock()

    @Volatile
    private var ctx: LlamaContext? = null

    @Volatile
    private var template: ChatTemplate = ChatTemplate(ChatStyle.ChatMl)

    @Volatile
    private var caps: ModelCapabilities = ModelCapabilities.TextOnly

    override val capabilities: ModelCapabilities get() = caps

    /** Context window negotiated with llama.cpp when the model was loaded. */
    @Volatile
    private var activeContext: Int = ModelLimits.DEFAULT_CONTEXT

    override val contextWindow: Int get() = activeContext

    @Volatile
    private var usedTokens: Int = 0

    @Volatile
    private var latestUsage: TokenUsage? = null

    override fun contextUsed(): Int = usedTokens

    override fun lastUsage(): TokenUsage? = latestUsage

    private val stopFlag = AtomicBoolean(false)
    private val activeEpoch = java.util.concurrent.atomic.AtomicLong(0)
    private val epochCounter = java.util.concurrent.atomic.AtomicLong(0)

    private val historyLock = Any()
    private val history = mutableListOf<GgufMsg>()

    private data class Outcome(
        val text: String,
        val needsEmit: Boolean,
        val streamed: Boolean,
    )

    /** One loading strategy; retried with smaller contexts when RAM runs out. */
    private data class Attempt(val context: Int, val useMmap: Boolean)

    private inline fun <T> withStateLock(block: () -> T): T {
        stateLock.lock()
        try {
            return block()
        } finally {
            stateLock.unlock()
        }
    }

    override suspend fun load() = withContext(Dispatchers.IO) {
        val file = store.fileFor(model)
        check(file.exists() && file.length() > 0) { "No GGUF model is installed" }

        val projector = store.mmprojFileFor(model)
        val limits = ModelLimits.forFile(model.format, file)
        val requested = limits.clamp(settings.get().contextSize)

        // Memory-safe ladder: mmap first (the model stays on disk and pages in
        // on demand, which is what makes multi-GB models loadable on a phone),
        // then a plain in-RAM copy with a smaller context, then the minimum.
        val attempts = buildList {
            add(Attempt(requested, useMmap = true))
            if (requested > REDUCED_CONTEXT) add(Attempt(REDUCED_CONTEXT, useMmap = false))
            add(Attempt(minOf(requested, MIN_CONTEXT_FALLBACK), useMmap = false))
        }.distinctBy { it.context to it.useMmap }

        var lastReason: String? = null
        for (attempt in attempts) {
            try {
                val loaded = openContext(file, projector, attempt)
                activeContext = attempt.context
                template = ChatTemplate.detect(loaded.modelDetails)
                caps = CapabilityDetector.gguf(loaded.modelDetails, hasProjector = projector != null)
                stopFlag.set(false)
                synchronized(historyLock) { history.clear() }
                usedTokens = 0
                latestUsage = null
                ctx = loaded
                return@withContext
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnsatisfiedLinkError) {
                error("GGUF engine could not start on this device (${e.message ?: "native library missing"})")
            } catch (t: Throwable) {
                lastReason = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                if (isFatalLoadError(lastReason)) break
            }
        }
        error(explainLoadFailure(lastReason, file, requested))
    }

    private fun openContext(file: File, projector: File?, attempt: Attempt): LlamaContext {
        val pfd = try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: Exception) {
            error("Cannot open the GGUF model file (${e.message ?: e.javaClass.simpleName})")
        }
        val fd = pfd.detachFd()

        val projectorFd = projector?.let { proj ->
            runCatching {
                ParcelFileDescriptor.open(proj, ParcelFileDescriptor.MODE_READ_ONLY).detachFd()
            }.getOrNull()
        }

        val params = buildMap<String, Any> {
            put("model", file.absolutePath)
            put("model_fd", fd)
            put("use_mmap", attempt.useMmap)
            put("use_mlock", false)
            put("n_ctx", attempt.context)
            put("embedding", false)
            put("n_batch", minOf(BATCH, attempt.context))
            put("n_threads", threadCount)
            put("n_gpu_layers", 0) // CPU only in this prebuilt AAR
            put("vocab_only", false)
            put("lora", "")
            put("lora_scaled", 1.0)
            put("rope_freq_base", 0.0)
            put("rope_freq_scale", 0.0)
            if (projectorFd != null) put("mmproj_fd", projectorFd)
        }

        return try {
            LlamaContext(1, params)
        } catch (e: UnsatisfiedLinkError) {
            // The native library never ran, so the detached fds are still ours.
            runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
            if (projectorFd != null) runCatching { ParcelFileDescriptor.adoptFd(projectorFd).close() }
            throw e
        }
        // Any other failure: the native side owns model_fd (it closes it), so we
        // must not touch it again.
    }

    override suspend fun applySettings() = Unit // read fresh at each generation

    override suspend fun resetConversation() {
        synchronized(historyLock) { history.clear() }
        usedTokens = 0
        latestUsage = null
    }

    /**
     * Rebuilds the conversation from a saved transcript. llama.cpp reuses the
     * KV cache for the common prompt prefix, so continuing a reopened chat works
     * exactly like an uninterrupted session.
     */
    override suspend fun hydrate(turns: List<ChatTurn>) {
        val clean = turns.mapNotNull { t ->
            val role = if (t.role == "assistant" || t.role == "agent") "assistant" else "user"
            t.text.trim().takeIf { it.isNotEmpty() }?.let { GgufMsg(role, it) }
        }
        synchronized(historyLock) {
            history.clear()
            history.addAll(clean)
        }
        latestUsage = null
        usedTokens = 0
        if (clean.isNotEmpty()) {
            val s = settings.get()
            val prompt = template.render(s.effectivePrompt(DEFAULT_SYSTEM_PROMPT), clean)
            usedTokens = runCatching { countTokens(prompt).coerceAtMost(activeContext) }.getOrDefault(0)
        }
    }

    override suspend fun close() {
        withContext(NonCancellable) {
            stopFlag.set(true)
            withStateLock { ctx?.stopCompletion() }
            withTimeoutOrNull(5_000) {
                nativeMutex.withLock {
                    val current = withStateLock {
                        val c = ctx
                        ctx = null
                        c
                    }
                    if (current != null) runCatching { current.release() }
                }
            }
        }
    }

    /**
     * Interrupts native generation immediately. Deliberately does NOT take
     * [nativeMutex]: the generation itself holds that mutex while blocked inside
     * llama.cpp, and stopping must never wait for it.
     */
    override fun stopGeneration() {
        activeEpoch.set(-1)
        stopFlag.set(true)
        withStateLock { runCatching { ctx?.stopCompletion() } }
    }

    /**
     * Stops native generation for [epoch] only. A previous stream finishing its
     * cleanup must never interrupt a newer request that already started.
     */
    private fun cancelEpoch(epoch: Long) {
        if (activeEpoch.compareAndSet(epoch, 0)) {
            stopFlag.set(true)
            withStateLock { runCatching { ctx?.stopCompletion() } }
        }
    }

    override fun stream(request: ChatRequest): Flow<String> {
        val epoch = epochCounter.incrementAndGet()
        activeEpoch.set(epoch)
        stopFlag.set(false)
        latestUsage = null
        return callbackFlow {
            launch(Dispatchers.IO) {
                try {
                    generate(request, epoch) { chunk -> trySend(chunk) }
                    close()
                } catch (e: CancellationException) {
                    close(e)
                } catch (t: Throwable) {
                    close(t)
                }
            }
            try {
                awaitClose { cancelEpoch(epoch) }
            } finally {
                cancelEpoch(epoch)
            }
        }.buffer(Channel.UNLIMITED)
    }

    private suspend fun generate(request: ChatRequest, epoch: Long, emitToken: (String) -> Unit) {
        val s = settings.get()
        val tmpl = template
        val toolbox = GgufToolbox(tools)

        // Resolve intent once, from the user's own words. No intent -> no tool
        // section in the prompt at all, so the model has nothing to call.
        val allowed = ToolIntent.allowedTools(request.text)
        val system = buildString {
            append(s.effectivePrompt(DEFAULT_SYSTEM_PROMPT).trim())
            val extra = request.extraContext.trim()
            if (extra.isNotEmpty()) {
                append("\n\n")
                append(extra)
            }
            val section = toolbox.promptSection(allowed)
            if (section.isNotEmpty()) {
                append("\n\n")
                append(section)
            }
        }

        val imagePath = request.imagePath?.takeIf { caps.vision }
        synchronized(historyLock) { history += GgufMsg("user", userContent(request.text, imagePath != null)) }

        var rounds = 0
        while (true) {
            coroutineContext.ensureActive()
            if (stopFlag.get() || epoch != activeEpoch.get()) return

            val (prompt, promptTokens) = buildPromptWithinBudget(system, tmpl)
            // The image only belongs to the user's first turn; re-attaching it
            // after a tool result would pay the vision-token cost twice.
            val outcome = completeOnce(prompt, s, tmpl, emitToken, if (rounds == 0) imagePath else null)

            // If the user pressed Stop (or the job was cancelled), keep whatever
            // was generated so the next message continues naturally, then finish
            // or propagate the cancellation. If a newer stream already took over,
            // leave its history untouched.
            if (stopFlag.get() || epoch != activeEpoch.get() || !coroutineContext.isActive) {
                if (shouldSavePartial(epoch)) savePartial(promptTokens, outcome.text)
                if (!coroutineContext.isActive) coroutineContext.ensureActive()
                return
            }

            val call = if (!outcome.streamed) parseToolCall(outcome.text, allowed) else null
            if (call != null) {
                if (rounds >= MAX_TOOL_ROUNDS) {
                    error("The model kept calling tools without giving an answer")
                }
                rounds++
                appendHistory(GgufMsg("assistant", outcome.text))
                val result = toolbox.execute(call, request.text)
                appendHistory(
                    GgufMsg(
                        "user",
                        "TOOL RESULT (${call.name}): $result\n" +
                            "Use this result to answer the user in plain text.",
                    )
                )
                continue
            }

            if (stopFlag.get() || epoch != activeEpoch.get()) {
                if (shouldSavePartial(epoch)) savePartial(promptTokens, outcome.text)
                return
            }

            val answer = outcome.text
            if (outcome.needsEmit && answer.isNotBlank()) emitToken(answer)
            if (answer.isNotBlank()) appendHistory(GgufMsg("assistant", answer))
            recordUsage(promptTokens, answer)
            return
        }
    }

    /** True when this stream was stopped/cancelled and no newer stream has started since. */
    private fun shouldSavePartial(epoch: Long): Boolean =
        epochCounter.get() == epoch && activeEpoch.get() <= epoch

    /** Keeps a stopped reply's partial text in history and records its usage. */
    private suspend fun savePartial(promptTokens: Int, generated: String) {
        val partial = generated.trim()
        if (partial.isEmpty()) return
        appendHistory(GgufMsg("assistant", partial))
        recordUsage(promptTokens, partial)
    }

    /** Counts output tokens after a turn and updates the live context meter. */
    private suspend fun recordUsage(promptTokens: Int, answer: String) {
        val out = if (answer.isBlank()) 0 else runCatching {
            withContext(NonCancellable) { countTokens(answer) }
        }.getOrDefault(0)
        latestUsage = TokenUsage(inputTokens = promptTokens, outputTokens = out)
        usedTokens = (promptTokens + out).coerceIn(0, activeContext)
    }

    /** Keeps the transcript readable and tells the model an image is attached. */
    private fun userContent(text: String, hasImage: Boolean): String {
        val trimmed = text.trim()
        if (!hasImage) return trimmed
        return if (trimmed.isEmpty()) "[The user attached an image. Describe and answer.]"
        else "$trimmed\n[An image is attached to this message.]"
    }

    private fun appendHistory(msg: GgufMsg) {
        synchronized(historyLock) { history += msg }
    }

    private fun maxNewTokens(): Int = minOf(MAX_NEW_TOKENS, maxOf(MIN_NEW_TOKENS, activeContext / 3))

    private suspend fun buildPromptWithinBudget(system: String, tmpl: ChatTemplate): Pair<String, Int> {
        val budget = activeContext - maxNewTokens() - 64
        while (true) {
            val snapshot = synchronized(historyLock) { history.toList() }
            val prompt = tmpl.render(system, snapshot)
            val tokens = countTokens(prompt)
            if (tokens <= budget) return prompt to tokens

            val trimmed = synchronized(historyLock) {
                if (history.size <= 1) {
                    false
                } else {
                    history.removeAt(0)
                    while (history.size > 1 && history.first().role == "assistant") history.removeAt(0)
                    true
                }
            }
            if (!trimmed) {
                error("This message is too long for the model's context window ($tokens tokens, limit $budget).")
            }
        }
    }

    private suspend fun countTokens(text: String): Int = nativeMutex.withLock {
        val c = ctx ?: error("GGUF engine is not loaded")
        c.tokenize(text).size
    }

    private suspend fun completeOnce(
        prompt: String,
        s: SettingsStore.Snapshot,
        tmpl: ChatTemplate,
        emitToken: (String) -> Unit,
        imagePath: String?,
    ): Outcome {
        val gate = AnswerGate(tmpl.stopMarkers, emitToken)
        val imageFd = imagePath?.let { path ->
            runCatching {
                ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY).detachFd()
            }.getOrNull()
        }
        val params = buildMap<String, Any> {
            put("prompt", prompt)
            put("emit_partial_completion", true)
            put("n_predict", maxNewTokens())
            put("temperature", s.temperature.toDouble())
            put("top_k", s.topK)
            put("top_p", s.topP.toDouble())
            put("min_p", 0.05)
            put("seed", -1)
            put("n_threads", threadCount)
            put("stop", tmpl.stopMarkers)
            if (imageFd != null) put("image_fds", listOf(imageFd))
        }
        nativeMutex.withLock {
            val c = ctx ?: error("GGUF engine is not loaded")
            gate.onStop = { runCatching { c.stopCompletion() } }
            c.setTokenCallback { chunk -> gate.feed(chunk) }
            c.completion(params)
        }
        val fin = gate.finish()
        return Outcome(fin.text, fin.needsEmit, fin.streamed)
    }

    companion object {
        private const val MAX_NEW_TOKENS = 1024
        private const val MIN_NEW_TOKENS = 128
        private const val MAX_TOOL_ROUNDS = 4
        private const val BATCH = 512
        private const val REDUCED_CONTEXT = 2048
        private const val MIN_CONTEXT_FALLBACK = 1024

        /** llama.cpp wants an explicit positive thread count; leave headroom for the UI. */
        private val threadCount: Int
            get() = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6)

        private fun isFatalLoadError(reason: String): Boolean {
            val r = reason.lowercase()
            return r.contains("architect") || r.contains("unsupported model") ||
                r.contains("unknown model") || r.contains("unknown architecture") ||
                r.contains("not gguf") || r.contains("invalid magic") ||
                r.contains("tensor") || r.contains("quant") || r.contains("vocab") ||
                r.contains("projector") || r.contains("mmproj") || r.contains("clip")
        }

        private fun explainLoadFailure(reason: String?, file: File, context: Int): String {
            val r = reason.orEmpty()
            val low = r.lowercase()
            val size = ModelStore.humanSize(file.length())
            val hint = when {
                low.contains("memory") || low.contains("alloc") || low.contains("oom") ->
                    "The phone ran out of RAM loading this $size model at $context tokens. " +
                        "Try a smaller quantization (Q4_K_M or Q4_0), lower the context size, or close other apps."
                low.contains("architect") || low.contains("unsupported model") || low.contains("unknown model") ->
                    "This model's architecture is not supported by the bundled llama.cpp build. " +
                        "Try a different GGUF file (for example a Llama, Gemma, Phi, Qwen or Mistral model)."
                low.contains("tensor") || low.contains("quant") ->
                    "This GGUF quantization is not supported by the bundled llama.cpp build. " +
                        "Try a Q4_K_M, Q4_0 or Q8_0 file."
                low.contains("vocab") || low.contains("tokenizer") ->
                    "The model file looks incomplete: its tokenizer/vocabulary could not be read. " +
                        "The download may be truncated."
                low.contains("projector") || low.contains("mmproj") ->
                    "The vision projector (mmproj) does not match this model. Use the mmproj from the same repository."
                else -> "llama.cpp could not load this $size model."
            }
            val detail = if (r.isNotBlank()) "\n\nDetails: $r" else ""
            return "Could not load the GGUF model. $hint$detail"
        }
    }
}

// -------------------------------------------------------------- chat messages --

internal data class GgufMsg(val role: String, val content: String)

// ----------------------------------------------------------- prompt templates --

private enum class ChatStyle { Gemma, Llama3, Phi3, Mistral, ChatMl }

private class ChatTemplate(
    val style: ChatStyle,
    val stopMarkers: List<String> = stopMarkersFor(style),
) {
    fun render(system: String, history: List<GgufMsg>): String = when (style) {
        ChatStyle.Gemma -> renderGemma(system, history)
        ChatStyle.Llama3 -> renderLlama3(system, history)
        ChatStyle.Phi3 -> renderPhi3(system, history)
        ChatStyle.Mistral -> renderMistral(system, history)
        ChatStyle.ChatMl -> renderChatMl(system, history)
    }

    // Gemma has no system role: the system prompt is prepended to the first user turn.
    private fun renderGemma(system: String, history: List<GgufMsg>): String {
        val sb = StringBuilder()
        var systemPending = system.isNotBlank()
        for (m in history) {
            if (m.role == "assistant") {
                sb.append("<start_of_turn>model\n").append(m.content.trim()).append("<end_of_turn>\n")
            } else {
                sb.append("<start_of_turn>user\n")
                if (systemPending) {
                    sb.append(system.trim()).append("\n\n")
                    systemPending = false
                }
                sb.append(m.content.trim()).append("<end_of_turn>\n")
            }
        }
        if (systemPending) sb.append("<start_of_turn>user\n").append(system.trim()).append("<end_of_turn>\n")
        sb.append("<start_of_turn>model\n")
        return sb.toString()
    }

    private fun renderLlama3(system: String, history: List<GgufMsg>): String {
        val sb = StringBuilder("<|begin_of_text|>")
        if (system.isNotBlank()) {
            sb.append("<|start_header_id|>system<|end_header_id|>\n\n")
                .append(system.trim()).append("<|eot_id|>")
        }
        for (m in history) {
            val role = if (m.role == "assistant") "assistant" else "user"
            sb.append("<|start_header_id|>").append(role).append("<|end_header_id|>\n\n")
                .append(m.content.trim()).append("<|eot_id|>")
        }
        sb.append("<|start_header_id|>assistant<|end_header_id|>\n\n")
        return sb.toString()
    }

    private fun renderPhi3(system: String, history: List<GgufMsg>): String {
        val sb = StringBuilder()
        if (system.isNotBlank()) {
            sb.append("<|system|>\n").append(system.trim()).append("<|end|>\n")
        }
        for (m in history) {
            val role = if (m.role == "assistant") "assistant" else "user"
            sb.append("<|").append(role).append("|>\n")
                .append(m.content.trim()).append("<|end|>\n")
        }
        sb.append("<|assistant|>\n")
        return sb.toString()
    }

    private fun renderMistral(system: String, history: List<GgufMsg>): String {
        val sb = StringBuilder()
        var systemPending = system.isNotBlank()
        for (m in history) {
            if (m.role == "assistant") {
                sb.append(" ").append(m.content.trim()).append("</s>")
            } else {
                sb.append("[INST] ")
                if (systemPending) {
                    sb.append(system.trim()).append("\n\n")
                    systemPending = false
                }
                sb.append(m.content.trim()).append(" [/INST]")
            }
        }
        if (systemPending) sb.insert(0, "[INST] " + system.trim() + "\n\n[/INST]")
        return sb.toString()
    }

    private fun renderChatMl(system: String, history: List<GgufMsg>): String {
        val sb = StringBuilder()
        if (system.isNotBlank()) {
            sb.append("<|im_start|>system\n").append(system.trim()).append("<|im_end|>\n")
        }
        for (m in history) {
            val role = if (m.role == "assistant") "assistant" else "user"
            sb.append("<|im_start|>").append(role).append("\n")
                .append(m.content.trim()).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>assistant\n")
        return sb.toString()
    }

    companion object {
        private fun stopMarkersFor(style: ChatStyle): List<String> = when (style) {
            ChatStyle.Gemma -> listOf("<end_of_turn>", "<start_of_turn>")
            ChatStyle.Llama3 -> listOf("<|eot_id|>", "<|end_of_text|>", "<|start_header_id|>")
            ChatStyle.Phi3 -> listOf("<|end|>", "<|endoftext|>")
            ChatStyle.Mistral -> listOf("</s>", "[INST]")
            ChatStyle.ChatMl -> listOf("<|im_end|>", "<|endoftext|>")
        }

        fun detect(details: Map<*, *>?): ChatTemplate {
            // loadModelDetails() nests the GGUF metadata key/value pairs under "metadata".
            val meta = details?.get("metadata") as? Map<*, *> ?: details
            val arch = meta?.get("general.architecture")?.toString()?.lowercase().orEmpty()
            val name = meta?.get("general.name")?.toString()?.lowercase().orEmpty()
            val rawTemplate = meta?.get("tokenizer.chat_template")?.toString().orEmpty()
            val signal = "$arch $name"
            fun has(s: String) = rawTemplate.contains(s, ignoreCase = true)

            val style = when {
                arch.startsWith("gemma") || has("<start_of_turn>") -> ChatStyle.Gemma
                has("<|start_header_id|>") -> ChatStyle.Llama3
                has("<|im_start|>") -> ChatStyle.ChatMl
                has("<|system|>") && has("<|end|>") -> ChatStyle.Phi3
                has("[INST]") -> ChatStyle.Mistral
                arch.startsWith("phi") -> ChatStyle.Phi3
                arch.startsWith("qwen") || signal.contains("smollm") || signal.contains("deepseek") -> ChatStyle.ChatMl
                arch.startsWith("mistral") || arch.startsWith("mixtral") -> ChatStyle.Mistral
                arch == "llama" && (signal.contains("llama-3") || signal.contains("llama 3") || signal.contains("llama3")) -> ChatStyle.Llama3
                else -> ChatStyle.ChatMl
            }
            return ChatTemplate(style)
        }
    }
}

// -------------------------------------------------------------- stream gating --

/**
 * Decides whether the model is producing a normal answer (stream it to the UI)
 * or a JSON tool call (buffer it until complete so it isn't shown to the user).
 * Also hides ` thinking...</think>` blocks and trims template stop markers.
 */
private class AnswerGate(
    stops: List<String>,
    private val emit: (String) -> Unit,
) {
    /** Set before the first token; lets the gate interrupt native generation at a stop marker. */
    var onStop: (() -> Unit)? = null

    private val stopMarkers = stops.filter { it.isNotEmpty() }.sortedByDescending { it.length }
    private val keepTail = ((stopMarkers.maxOfOrNull { it.length } ?: 1) - 1).coerceAtLeast(0)

    private val head = StringBuilder()
    private val out = StringBuilder()
    private val shown = StringBuilder()
    private val thinkBuf = StringBuilder()
    private var decided = false
    private var streaming = false
    private var inThink = false
    private var stopped = false
    private var nativeStopped = false

    data class Finished(val text: String, val needsEmit: Boolean, val streamed: Boolean)

    /** The JNI wrapper ignores the `stop` parameter, so we trim markers and stop the loop ourselves. */
    private fun stopNative() {
        if (nativeStopped) return
        nativeStopped = true
        onStop?.invoke()
    }

    fun feed(chunk: String) {
        if (chunk.isEmpty() || stopped) return
        if (inThink) {
            consumeThink(chunk)
            return
        }
        if (decided) {
            if (streaming) {
                appendOutput(chunk)
            } else {
                head.append(chunk)
                val hit = earliestStop(head)
                if (hit >= 0) {
                    head.setLength(hit)
                    stopped = true
                    stopNative()
                }
            }
            return
        }
        head.append(chunk)
        val trimmed = head.toString().trimStart()
        if (trimmed.isEmpty()) return
        val lower = trimmed.lowercase()

        // Wait while the output could still become a  thinking block.
        if (trimmed.length < THINK_OPEN.length && THINK_OPEN.startsWith(trimmed, ignoreCase = true)) return
        if (trimmed.startsWith(THINK_OPEN, ignoreCase = true)) {
            val rest = trimmed.substring(THINK_OPEN.length)
            head.clear()
            inThink = true
            if (rest.isNotEmpty()) consumeThink(rest)
            return
        }

        val first = trimmed[0]
        val toolLikeStart = first == '{' || first == '`' ||
            TOOL_PREFIXES.any { lower.startsWith(it) }
        if (toolLikeStart) {
            decided = true
            streaming = false
            return
        }
        if (lower.length < 6 && TOOL_PREFIXES.any { it.startsWith(lower) }) return

        decided = true
        streaming = true
        val buffered = head.toString()
        head.clear()
        appendOutput(buffered)
    }

    private fun consumeThink(chunk: String) {
        thinkBuf.append(chunk)
        val joined = thinkBuf.toString()
        val closeIdx = joined.indexOf(THINK_CLOSE, ignoreCase = true)
        if (closeIdx >= 0) {
            val rest = joined.substring(closeIdx + THINK_CLOSE.length)
            thinkBuf.clear()
            inThink = false
            if (rest.isNotEmpty()) feed(rest)
        }
    }

    private fun appendOutput(text: String) {
        if (stopped || text.isEmpty()) return
        out.append(text)
        val hit = earliestStop(out)
        if (hit >= 0) {
            emitText(out.substring(0, hit))
            out.clear()
            stopped = true
            stopNative()
            return
        }
        if (out.length > keepTail) {
            val n = out.length - keepTail
            emitText(out.substring(0, n))
            out.delete(0, n)
        }
    }

    private fun earliestStop(s: CharSequence): Int {
        var best = -1
        for (m in stopMarkers) {
            val i = s.indexOf(m, ignoreCase = false)
            if (i >= 0 && (best < 0 || i < best)) best = i
        }
        return best
    }

    private fun emitText(s: String) {
        if (s.isEmpty()) return
        emit(s)
        shown.append(s)
    }

    fun finish(): Finished {
        if (decided && streaming) {
            if (!stopped) {
                val hit = earliestStop(out)
                if (hit >= 0) {
                    emitText(out.substring(0, hit))
                } else {
                    val raw = out.toString()
                    val partial = trailingPartialStop(raw)
                    val safe = if (partial > 0) raw.substring(0, raw.length - partial) else raw
                    emitText(safe)
                }
                out.clear()
            }
            return Finished(shown.toString(), needsEmit = false, streamed = true)
        }
        if (inThink) return Finished("", needsEmit = false, streamed = false)
        var candidate = head.toString()
        val stopIdx = earliestStop(candidate)
        if (stopIdx >= 0) candidate = candidate.substring(0, stopIdx)
        candidate = candidate.trim()
        return Finished(candidate, needsEmit = true, streamed = false)
    }

    /** Longest suffix of [s] that is a proper prefix of some stop marker. */
    private fun trailingPartialStop(s: String): Int {
        var max = 0
        for (m in stopMarkers) {
            val limit = minOf(m.length - 1, s.length)
            for (len in limit downTo 1) {
                if (s.regionMatches(s.length - len, m, 0, len)) {
                    if (len > max) max = len
                    break
                }
            }
        }
        return max
    }

    companion object {
        private const val THINK_OPEN = " thinking"
        private const val THINK_CLOSE = "</think>"
        private val TOOL_PREFIXES = listOf("tool", "<tool", "json", "<|tool")
    }
}
