package com.fahad.offlineagent.agent

import kotlinx.coroutines.flow.Flow

/** One stored turn of a conversation, used to re-hydrate a backend when reopening a chat. */
data class ChatTurn(
    /** "user" or "assistant". */
    val role: String,
    val text: String,
)

/** One user turn: text plus an optional attached image file path and extra prompt context. */
data class ChatRequest(
    val text: String,
    val imagePath: String? = null,
    /**
     * Extra system guidance for this turn (remembered facts, live web results).
     * GGUF appends it to the system prompt; LiteRT-LM prefixes the user message.
     */
    val extraContext: String = "",
    /**
     * True when the app already ran web search for this message and put the
     * results in [extraContext]; the backend then skips offering/calling the
     * `web_search` tool again.
     */
    val webSearchPreFetched: Boolean = false,
)

/** Token accounting for one generated reply. */
data class TokenUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
)

/**
 * One on-device inference backend behind [AgentEngine]. LiteRT-LM and GGUF each
 * have their own implementation; both expose the same streaming chat contract,
 * the capabilities of the loaded model, conversation hydration and token usage.
 */
internal interface ChatBackend {
    /** What the loaded model can do, detected from the model itself. */
    val capabilities: ModelCapabilities

    /** Total context window in tokens of the loaded engine. */
    val contextWindow: Int

    /** Tokens currently occupied in the model context (prompt + generated). */
    fun contextUsed(): Int

    /** Token usage of the most recent turn, or null while a turn is streaming. */
    fun lastUsage(): TokenUsage?

    /** Loads the model file. Heavy — call off the main thread. */
    suspend fun load()

    /** Re-applies generation settings (prompt / sampling) where needed. */
    suspend fun applySettings()

    /**
     * Replaces the model-side conversation with [turns] (oldest first) so a saved
     * chat can be continued, or an edited message can regenerate from that point.
     */
    suspend fun hydrate(turns: List<ChatTurn>)

    /** Streams the reply. Cancelling the collector stops generation. */
    fun stream(request: ChatRequest): Flow<StreamEvent>

    /** Immediately interrupts any running native generation (safe from any thread). */
    fun stopGeneration()

    /** Drops the model-side conversation history. */
    suspend fun resetConversation()

    /** Stops any active generation and releases native resources. */
    suspend fun close()
}
