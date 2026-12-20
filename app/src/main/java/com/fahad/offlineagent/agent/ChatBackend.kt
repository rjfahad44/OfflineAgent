package com.fahad.offlineagent.agent

import kotlinx.coroutines.flow.Flow

/** One user turn: text plus an optional attached image file path. */
data class ChatRequest(
    val text: String,
    val imagePath: String? = null,
)

/**
 * One on-device inference backend behind [AgentEngine]. LiteRT-LM and GGUF each
 * have their own implementation; both expose the same streaming chat contract,
 * the capabilities of the loaded model, and optional image input.
 */
internal interface ChatBackend {
    /** What the loaded model can do, detected from the model itself. */
    val capabilities: ModelCapabilities

    /** Loads the model file. Heavy — call off the main thread. */
    suspend fun load()

    /** Re-applies generation settings (prompt / sampling) where needed. */
    suspend fun applySettings()

    /** Streams the reply. Cancelling the collector stops generation. */
    fun stream(request: ChatRequest): Flow<String>

    /** Drops the model-side conversation history. */
    suspend fun resetConversation()

    /** Stops any active generation and releases native resources. */
    suspend fun close()
}
