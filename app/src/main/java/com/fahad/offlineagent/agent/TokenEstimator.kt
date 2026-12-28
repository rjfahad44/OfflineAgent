package com.fahad.offlineagent.agent

import java.util.Locale

/**
 * Multilingual token estimator for English, Bangla (unicode), Banglish, and code blocks.
 *
 * Provides accurate token counts without needing heavy native tokenizer calls on every
 * keystroke or UI render, ensuring context windows are strictly managed and native
 * model OOM/context overflows are prevented.
 */
object TokenEstimator {

    /**
     * Estimates the token count for a piece of text.
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0

        var tokenCount = 0
        var pos = 0
        val len = text.length

        while (pos < len) {
            val codePoint = text.codePointAt(pos)
            val charCount = Character.charCount(codePoint)

            when {
                // Bengali script range (U+0980..U+09FF)
                codePoint in 0x0980..0x09FF -> {
                    // In BPE tokenizers (like Llama/Gemma), Bengali characters take ~1 token per 1.5-2 characters
                    tokenCount += 1
                    pos += charCount
                    // Skip next char if it's part of the same Bengali cluster (vowel sign/hasanta)
                    if (pos < len && text.codePointAt(pos) in 0x0980..0x09FF) {
                        pos += Character.charCount(text.codePointAt(pos))
                    }
                }
                // ASCII letters & digits
                codePoint in 0x0021..0x007E -> {
                    // Count words/subwords: scan contiguous ASCII block
                    val start = pos
                    while (pos < len && text.codePointAt(pos) in 0x0021..0x007E) {
                        pos += Character.charCount(text.codePointAt(pos))
                    }
                    val blockLen = pos - start
                    // Standard English ratio: ~3.8 chars per token for text/code
                    tokenCount += (blockLen + 3) / 4
                }
                // Whitespace & newlines
                Character.isWhitespace(codePoint) -> {
                    tokenCount += 1
                    pos += charCount
                }
                // Other Unicode (Emojis, CJK, Symbols)
                else -> {
                    tokenCount += 1
                    pos += charCount
                }
            }
        }

        return tokenCount.coerceAtLeast(1)
    }

    /**
     * Estimates tokens for a single conversation turn including role overhead.
     */
    fun estimateTurnTokens(role: String, text: String): Int {
        val roleCost = if (role.lowercase(Locale.ROOT) == "system") 4 else 6
        return roleCost + estimateTokens(text)
    }

    /**
     * Estimates total tokens occupied by prompt, system instructions, and history turns.
     */
    fun estimateTotalTokens(
        systemPrompt: String,
        extraContext: String,
        turns: List<ChatTurn>,
    ): Int {
        var total = estimateTurnTokens("system", systemPrompt)
        if (extraContext.isNotBlank()) {
            total += estimateTokens(extraContext) + 4
        }
        for (turn in turns) {
            total += estimateTurnTokens(turn.role, turn.text)
        }
        return total
    }
}
