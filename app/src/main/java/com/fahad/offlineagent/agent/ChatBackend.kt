package com.fahad.offlineagent.agent

import kotlinx.coroutines.flow.Flow

/**
 * One on-device inference backend behind [AgentEngine]. LiteRT-LM and GGUF each
 * have their own implementation; both expose the same streaming chat contract.
 */
internal interface ChatBackend {
    /** Loads the model file. Heavy — call off the main thread. */
    suspend fun load()

    /** Re-applies generation settings (prompt / sampling) where needed. */
    suspend fun applySettings()

    /** Streams the reply. Cancelling the collector stops generation. */
    fun stream(prompt: String): Flow<String>

    /** Drops the model-side conversation history. */
    suspend fun resetConversation()

    /** Stops any active generation and releases native resources. */
    suspend fun close()
}
