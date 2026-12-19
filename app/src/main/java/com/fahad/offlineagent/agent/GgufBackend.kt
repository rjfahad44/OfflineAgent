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
 *  - runs a small JSON tool loop against [AgentTools] so the assistant can still
 *    set timers, save notes, open apps, etc.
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

    /** Context window negotiated with llama.cpp when the model was loaded. */
    @Volatile
    private var activeContext: Int = ModelLimits.DEFAULT_CONTEXT

    private val stopFlag = AtomicBoolean(false)

    private val historyLock = Any()
    private val history = mutableListOf<GgufMsg>()

    private data class Outcome(
        val text: String,
        val needsEmit: Boolean,
        val streamed: Boolean,
    )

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

        val pfd = try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: Exception) {
            error("Cannot open the GGUF model file (${e.message ?: e.javaClass.simpleName})")
        }
        val fd = pfd.detachFd()

        val limits = ModelLimits.forFile(model.format, file)
        val context = limits.clamp(settings.get().contextSize)

        val params = mapOf<String, Any>(
            "model" to file.absolutePath,
            "model_fd" to fd,
            "use_mmap" to false,
            "use_mlock" to false,
            "n_ctx" to context,
            "embedding" to false,
            "n_batch" to 512,
            "n_threads" to 0, // let the native side pick (2-4 threads)
            "n_gpu_layers" to 0, // CPU only in this prebuilt AAR
            "vocab_only" to false,
            "lora" to "",
            "lora_scaled" to 1.0,
            "rope_freq_base" to 0.0,
            "rope_freq_scale" to 0.0,
        )
        val loaded = try {
            LlamaContext(1, params)
        } catch (e: UnsatisfiedLinkError) {
            // The native library never ran, so the detached fd is still ours.
            runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
            error("GGUF engine could not start on this device (${e.message ?: "native library missing"})")
        } catch (t: Throwable) {
            // Native initContextWithFd owns model_fd once it is called (it closes it).
            val reason = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            error(if (reason.startsWith("Failed to initialize")) reason else "Could not load GGUF model: $reason")
        }
        // Native initContextWithFd duplicates and closes model_fd, so it owns it now.
        activeContext = context
        template = ChatTemplate.detect(loaded.modelDetails)
        stopFlag.set(false)
        synchronized(historyLock) { history.clear() }
        ctx = loaded
    }

    override suspend fun applySettings() = Unit // read fresh at each generation

    override suspend fun resetConversation() {
        synchronized(historyLock) { history.clear() }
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

    private fun stopGeneration() {
        stopFlag.set(true)
        withStateLock { ctx?.stopCompletion() }
    }

    override fun stream(prompt: String): Flow<String> = callbackFlow {
        stopFlag.set(false)
        launch(Dispatchers.IO) {
            try {
                generate(prompt) { chunk -> trySend(chunk) }
                close()
            } catch (e: CancellationException) {
                close(e)
            } catch (t: Throwable) {
                close(t)
            }
        }
        try {
            awaitClose { stopGeneration() }
        } finally {
            stopGeneration()
        }
    }.buffer(Channel.UNLIMITED)

    private suspend fun generate(userPrompt: String, emitToken: (String) -> Unit) {
        val s = settings.get()
        val tmpl = template
        val toolbox = GgufToolbox(tools)
        val system = buildString {
            append(s.effectivePrompt(DEFAULT_SYSTEM_PROMPT).trim())
            append("\n\n")
            append(toolbox.promptSection())
        }
        synchronized(historyLock) { history += GgufMsg("user", userPrompt) }

        var rounds = 0
        while (true) {
            coroutineContext.ensureActive()
            if (stopFlag.get()) return

            val prompt = buildPromptWithinBudget(system, tmpl)
            val outcome = completeOnce(prompt, s, tmpl, emitToken)

            // If the user pressed Stop, keep whatever was generated so the next
            // message continues naturally, then propagate the cancellation.
            if (!coroutineContext.isActive) {
                val partial = outcome.text.trim()
                if (partial.isNotEmpty()) appendHistory(GgufMsg("assistant", partial))
                coroutineContext.ensureActive()
            }
            if (stopFlag.get()) return

            val call = if (!outcome.streamed) parseToolCall(outcome.text) else null
            if (call != null) {
                if (rounds >= MAX_TOOL_ROUNDS) {
                    error("The model kept calling tools without giving an answer")
                }
                rounds++
                appendHistory(GgufMsg("assistant", outcome.text))
                val result = toolbox.execute(call)
                appendHistory(
                    GgufMsg(
                        "user",
                        "TOOL RESULT (${call.name}): $result\n" +
                            "Use this result to answer the user. Reply with only a JSON tool call if another tool is still needed.",
                    )
                )
                continue
            }

            val answer = outcome.text
            if (outcome.needsEmit && answer.isNotBlank()) emitToken(answer)
            if (answer.isNotBlank()) appendHistory(GgufMsg("assistant", answer))
            return
        }
    }

    private fun appendHistory(msg: GgufMsg) {
        synchronized(historyLock) { history += msg }
    }

    private fun maxNewTokens(): Int = minOf(MAX_NEW_TOKENS, maxOf(MIN_NEW_TOKENS, activeContext / 3))

    private suspend fun buildPromptWithinBudget(system: String, tmpl: ChatTemplate): String {
        val budget = activeContext - maxNewTokens() - 64
        while (true) {
            val snapshot = synchronized(historyLock) { history.toList() }
            val prompt = tmpl.render(system, snapshot)
            val tokens = countTokens(prompt)
            if (tokens <= budget) return prompt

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
    ): Outcome {
        val gate = AnswerGate(tmpl.stopMarkers, emitToken)
        val params = mapOf<String, Any>(
            "prompt" to prompt,
            "emit_partial_completion" to true,
            "n_predict" to maxNewTokens(),
            "temperature" to s.temperature.toDouble(),
            "top_k" to s.topK,
            "top_p" to s.topP.toDouble(),
            "min_p" to 0.05,
            "seed" to -1,
            "n_threads" to 0,
            "stop" to tmpl.stopMarkers,
        )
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
 * Also hides `<think>...</think>` blocks and trims template stop markers.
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

        // Wait while the output could still become a <think> block.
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
        private const val THINK_OPEN = "<think>"
        private const val THINK_CLOSE = "</think>"
        private val TOOL_PREFIXES = listOf("tool", "<tool", "json", "<|tool")
    }
}
