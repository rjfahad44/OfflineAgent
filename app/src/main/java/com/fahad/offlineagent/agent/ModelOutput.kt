package com.fahad.offlineagent.agent

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Events a backend emits while generating one assistant reply. Thinking and
 * answer deltas are streamed live; tool activity events let the UI show a
 * friendly label instead of raw tool-call JSON.
 */
sealed interface StreamEvent {
    data class Thinking(val delta: String) : StreamEvent
    /**
     * A model without a leading think open tag emitted reasoning followed by a
     * lone close tag. [answer] is the text already streamed as visible answer
     * that belongs to thinking and must be moved before the rest of the reply.
     */
    data class ThinkingRecovered(val answer: String) : StreamEvent
    data object ThinkingFinished : StreamEvent
    data class Answer(val delta: String) : StreamEvent
    data class ToolStarted(val id: Long, val toolName: String) : StreamEvent
    data class ToolFinished(val id: Long, val failed: Boolean = false) : StreamEvent
}

internal data class ToolLabels(val progress: String, val done: String, val failed: String)

internal object ToolLabelCatalog {
    fun labels(toolName: String): ToolLabels = when (toolName.lowercase(Locale.ROOT)) {
        "getcurrenttime" -> ToolLabels("Getting current time…", "Got current time", "Couldn't get current time")
        "settimer" -> ToolLabels("Setting timer…", "Timer set", "Couldn't set timer")
        "setalarm" -> ToolLabels("Setting alarm…", "Alarm set", "Couldn't set alarm")
        "savenote" -> ToolLabels("Saving note…", "Note saved", "Couldn't save note")
        "searchnotes" -> ToolLabels("Searching notes…", "Notes searched", "Couldn't search notes")
        "sum" -> ToolLabels("Calculating…", "Calculated", "Couldn't calculate")
        "web_search" -> ToolLabels("Searching the web…", "Web search done", "Couldn't search the web")
        "local_search" -> ToolLabels("Searching local notes…", "Local notes searched", "Couldn't search local notes")
        "listapps" -> ToolLabels("Listing apps…", "Apps listed", "Couldn't list apps")
        "openapp" -> ToolLabels("Opening app…", "App opened", "Couldn't open app")
        "getbatterystatus" -> ToolLabels("Checking battery…", "Battery checked", "Couldn't check battery")
        "getstorageinfo" -> ToolLabels("Checking storage…", "Storage checked", "Couldn't check storage")
        "copytext" -> ToolLabels("Copying text…", "Text copied", "Couldn't copy text")
        else -> ToolLabels("Executing tool…", "Tool completed", "Tool failed")
    }
}

/** Tool names exposed by [GgufToolbox], duplicated here only as a safe default for legacy text. */
internal val DEFAULT_KNOWN_TOOLS: Set<String> = setOf(
    "getCurrentTime", "setTimer", "setAlarm", "saveNote", "searchNotes", "web_search", "sum",
    "listApps", "openApp", "getBatteryStatus", "getStorageInfo", "copyText",
)

internal data class ParsedOutput(val thinking: String, val visible: String)

internal object ModelOutput {
    /**
     * Splits already-generated text into thinking and visible answer. Used for
     * legacy persisted messages and for defensively cleaning loaded history.
     */
    fun split(raw: String, knownTools: Set<String> = DEFAULT_KNOWN_TOOLS): ParsedOutput {
        if (raw.isEmpty()) return ParsedOutput("", "")
        val parser = ModelStreamParser(
            stopMarkers = emptyList(),
            knownTools = knownTools,
            stopOnToolCall = false,
        )
        val events = parser.feed(raw) + parser.finish().events
        val thinking = StringBuilder()
        val visible = StringBuilder()
        var gapBeforeNextThought = false
        var answerBreakPending = false
        for (event in events) {
            when (event) {
                is StreamEvent.Thinking -> {
                    if (gapBeforeNextThought && thinking.isNotEmpty()) thinking.append("\n\n")
                    gapBeforeNextThought = false
                    thinking.append(event.delta)
                    if (visible.isNotBlank()) answerBreakPending = true
                }
                is StreamEvent.ThinkingRecovered -> {
                    val prior = event.answer
                    if (prior.isNotEmpty()) {
                        if (visible.endsWith(prior)) {
                            visible.setLength(visible.length - prior.length)
                        } else {
                            visible.setLength(0)
                        }
                        if (thinking.isNotEmpty()) thinking.append("\n\n")
                        thinking.append(prior)
                    }
                    if (visible.isNotBlank()) answerBreakPending = true
                    gapBeforeNextThought = false
                }
                StreamEvent.ThinkingFinished -> {
                    if (thinking.isNotEmpty()) gapBeforeNextThought = true
                    if (visible.isNotBlank()) answerBreakPending = true
                }
                is StreamEvent.Answer -> {
                    if (event.delta.isNotEmpty()) {
                        if (answerBreakPending) {
                            answerBreakPending = false
                            if (visible.isNotBlank()) {
                                while (visible.isNotEmpty() && visible.last().isWhitespace()) {
                                    visible.setLength(visible.length - 1)
                                }
                                visible.append("\n\n")
                            }
                        }
                        visible.append(event.delta.trimStart())
                    }
                }
                is StreamEvent.ToolStarted, is StreamEvent.ToolFinished ->
                    if (visible.isNotBlank()) answerBreakPending = true
            }
        }
        return ParsedOutput(thinking.toString().trim(), visible.toString().trim())
    }
}

private val THINK_OPENS = listOf(
    "\u003cthink\u003e", "\u003cthinking\u003e", "\u003creasoning\u003e", "\u003cthought\u003e",
    "\u003c|think|\u003e", "\u003c|thinking|\u003e", "\u003c|thought|\u003e", "\u003c|reasoning|\u003e",
    "\u003c|begin_of_thought|\u003e", "\u003c|begin_of_reasoning|\u003e",
    "\u003creasoning_start\u003e",
).sortedByDescending { it.length }

private val THINK_CLOSES = listOf(
    "\u003c/think\u003e", "\u003c/thinking\u003e", "\u003c/reasoning\u003e", "\u003c/thought\u003e",
    "\u003c|/think|\u003e", "\u003c|/thinking|\u003e", "\u003c|/thought|\u003e", "\u003c|/reasoning|\u003e",
    "\u003c|end_of_thought|\u003e", "\u003c|end_of_reasoning|\u003e",
    "\u003creasoning_end\u003e",
).sortedByDescending { it.length }
private val WRAPPER_OPEN_PREFIXES = listOf(
    "<|tool▁calls▁begin|>", "<|tool_call_begin|>", "<|tool_call|>",
    "<function_calls", "<function_call", "<tool_calls", "<tool_call",
    "<|python_tag|>", "[TOOL_CALLS]",
).sortedByDescending { it.length }

private val IGNORED_CLOSE_TOKENS = listOf(
    "<|tool▁calls▁end|>", "<|tool_call_end|>", "<|/tool_call|>",
    "</function_calls>", "</function_call>", "</tool_calls>", "</tool_call>",
    "[/TOOL_CALLS]",
).sortedByDescending { it.length }

private val TOOL_WORD_PREFIXES = listOf("tool", "json", "function")

private fun isWrapperOpen(s: String): Boolean =
    WRAPPER_OPEN_PREFIXES.any { s.startsWith(it, ignoreCase = true) }

private fun earliestMarker(s: String, markers: List<String>, ignoreCase: Boolean): Pair<Int, Int>? {
    var best = -1
    var bestLen = 0
    for (m in markers) {
        val i = if (ignoreCase) s.indexOf(m, ignoreCase = true) else s.indexOf(m)
        if (i >= 0 && (best < 0 || i < best)) {
            best = i
            bestLen = m.length
        }
    }
    return if (best >= 0) best to bestLen else null
}

/**
 * Streaming parser/gate shared by both backends. It hides think tags while
 * forwarding thinking content, streams normal answers, and either stops on or
 * suppresses tool-call payloads (JSON objects/arrays, wrapped or fenced).
 */
internal class ModelStreamParser(
    stopMarkers: List<String>,
    private val knownTools: Set<String> = DEFAULT_KNOWN_TOOLS,
    private val stopOnToolCall: Boolean,
) {
    data class Result(
        val events: List<StreamEvent>,
        val toolRaw: String?,
        val toolCalls: List<ToolCall>,
        val answer: String,
        val thinking: String,
    )

    private enum class Phase { START, THINK, ANSWER, CANDIDATE, DONE }

    private enum class DecisionKind { Pending, Tool, Invalid, NotTool }
    private data class Decision(
        val kind: DecisionKind,
        val consumeEnd: Int = 0,
        val raw: String = "",
        val calls: List<ToolCall> = emptyList(),
        val literalFence: Boolean = false,
    )

    var onNativeStop: (() -> Unit)? = null

    private val stops = stopMarkers.filter { it.isNotEmpty() }.sortedByDescending { it.length }
    private val maxStopLen = stops.maxOfOrNull { it.length } ?: 0
    private val maxCloseLen = THINK_CLOSES.maxOfOrNull { it.length } ?: 0

    private val buf = StringBuilder()
    private val events = ArrayList<StreamEvent>()
    private val answerTotal = StringBuilder()
    private val thinkingTotal = StringBuilder()
    private var toolRaw: String? = null
    private var toolCalls: List<ToolCall> = emptyList()
    private var phase = Phase.START
    private var nativeStopped = false
    private var finished = false
    private var finishing = false
    /** A close tag without an open tag can recover prior answer text as thinking once per segment. */
    private var allowCloseRecovery = true
    private var collectingToolCalls = false
    private var literalAnswerPrefixLen = 0
    private var recoverableAnswerStart = 0
    private var plainFence = false
    private var expectFenceClose = false
    private var toolEventId = 0L
    private val pendingToolIds = ArrayList<Long>()

    fun feed(chunk: String): List<StreamEvent> {
        if (chunk.isEmpty() || finished || phase == Phase.DONE) return emptyList()
        buf.append(chunk)
        drain(atEnd = false)
        return drainEvents()
    }

    fun finish(): Result {
        if (!finished) {
            finished = true
            finishing = true
            if (phase != Phase.DONE) {
                drain(atEnd = true)
                phase = Phase.DONE
            }
            finishPendingTools()
        }
        return Result(
            events = drainEvents(),
            toolRaw = toolRaw,
            toolCalls = toolCalls,
            answer = answerTotal.toString(),
            thinking = thinkingTotal.toString(),
        )
    }

    private fun finishPendingTools(failed: Boolean = false) {
        if (pendingToolIds.isEmpty()) return
        for (id in pendingToolIds) events += StreamEvent.ToolFinished(id, failed)
        pendingToolIds.clear()
    }

    private fun drainEvents(): List<StreamEvent> {
        if (events.isEmpty()) return emptyList()
        val copy = events.toList()
        events.clear()
        return copy
    }

    private fun stopNative() {
        if (nativeStopped || finishing) return
        nativeStopped = true
        onNativeStop?.invoke()
    }

    private fun drain(atEnd: Boolean) {
        var guard = 0
        while (guard++ < 10_000) {
            val progressed = when (phase) {
                Phase.DONE -> return
                Phase.START -> stepStart(atEnd)
                Phase.THINK -> stepThink(atEnd)
                Phase.ANSWER -> stepAnswer(atEnd)
                Phase.CANDIDATE -> stepCandidate(atEnd)
            }
            if (!progressed) return
        }
    }

    private fun stepStart(atEnd: Boolean): Boolean {
        if (buf.isEmpty()) return false
        var lead = 0
        while (lead < buf.length && buf[lead].isWhitespace()) lead++
        if (lead > 0) buf.delete(0, lead)
        if (buf.isEmpty()) return false
        val s = buf.toString()

        if (expectFenceClose) {
            when {
                s.startsWith("```") -> {
                    buf.delete(0, 3)
                    expectFenceClose = false
                    return true
                }
                "```".startsWith(s) -> {
                    if (atEnd) {
                        buf.clear()
                        expectFenceClose = false
                    }
                    return false
                }
                else -> expectFenceClose = false
            }
        }

        val ignored = IGNORED_CLOSE_TOKENS.firstOrNull { s.startsWith(it, ignoreCase = true) }
        if (ignored != null) {
            buf.delete(0, ignored.length)
            return true
        }
        if (IGNORED_CLOSE_TOKENS.any { it.length > s.length && it.startsWith(s, ignoreCase = true) }) {
            if (atEnd) buf.clear()
            return false
        }

        if (collectingToolCalls) {
            val wrapperFull = WRAPPER_OPEN_PREFIXES.any { s.startsWith(it, ignoreCase = true) }
            val mayBeWrapper = WRAPPER_OPEN_PREFIXES.any { it.startsWith(s, ignoreCase = true) } ||
                (s.startsWith("`") && "```".startsWith(s))
            val rawJsonStart = (s.startsWith("{") || s.startsWith("[")) && !mayBeWrapper
            if (wrapperFull || rawJsonStart || s.startsWith("```")) {
                phase = Phase.CANDIDATE
                return true
            }
            if (mayBeWrapper) {
                if (atEnd) {
                    buf.clear()
                    phase = Phase.DONE
                }
                return false
            }
            stopNative()
            buf.clear()
            phase = Phase.DONE
            return false
        }

        val thinkOpen = THINK_OPENS.firstOrNull { s.startsWith(it, ignoreCase = true) }
        if (thinkOpen != null) {
            buf.delete(0, thinkOpen.length)
            allowCloseRecovery = false
            phase = Phase.THINK
            return true
        }
        if (THINK_OPENS.any { it.length > s.length && it.startsWith(s, ignoreCase = true) }) {
            if (atEnd) buf.clear()
            return false
        }

        val wrapper = WRAPPER_OPEN_PREFIXES.firstOrNull { s.startsWith(it, ignoreCase = true) }
        if (wrapper != null) {
            phase = Phase.CANDIDATE
            return true
        }
        if (WRAPPER_OPEN_PREFIXES.any { it.length > s.length && it.startsWith(s, ignoreCase = true) }) {
            if (atEnd) buf.clear()
            return false
        }

        if (s.startsWith("`")) {
            if (s.length < 3 && "```".startsWith(s)) {
                if (atEnd) {
                    phase = Phase.ANSWER
                    return true
                }
                return false
            }
            if (s.startsWith("```")) {
                phase = Phase.CANDIDATE
                return true
            }
        }

        if (s[0] == '{' || s[0] == '[') {
            phase = Phase.CANDIDATE
            return true
        }

        val word = TOOL_WORD_PREFIXES.firstOrNull { prefix ->
            s.startsWith(prefix, ignoreCase = true) &&
                (s.length == prefix.length || !s[prefix.length].isLetterOrDigit())
        }
        if (word != null) {
            var j = word.length
            var sawJson = false
            while (j < s.length && j - word.length <= 24) {
                val c = s[j]
                if (c == '{' || c == '[' || c == '`') {
                    sawJson = true
                    break
                }
                if (c.isLetterOrDigit() || c.isWhitespace() || c == ':' || c == '=' || c == '(' || c == '_' || c == '-') {
                    j++
                    continue
                }
                break
            }
            if (sawJson) {
                phase = Phase.CANDIDATE
                return true
            }
            if (j == s.length && !atEnd && s.length - word.length <= 24) return false
        } else if (TOOL_WORD_PREFIXES.any { it.length > s.length && it.startsWith(s, ignoreCase = true) }) {
            if (!atEnd) return false
        }

        phase = Phase.ANSWER
        return true
    }

    private fun stepThink(atEnd: Boolean): Boolean {
        if (buf.isEmpty()) {
            if (atEnd) {
                events += StreamEvent.ThinkingFinished
                phase = Phase.DONE
            }
            return false
        }
        val s = buf.toString()
        val closeHit = earliestMarker(s, THINK_CLOSES, ignoreCase = true)
        val stopHit = earliestMarker(s, stops, ignoreCase = false)
        if (stopHit != null && (closeHit == null || stopHit.first <= closeHit.first)) {
            if (stopHit.first > 0) emitThinking(s.substring(0, stopHit.first))
            buf.clear()
            events += StreamEvent.ThinkingFinished
            phase = Phase.DONE
            stopNative()
            return false
        }
        if (closeHit != null) {
            if (closeHit.first > 0) emitThinking(s.substring(0, closeHit.first))
            buf.delete(0, closeHit.first + closeHit.second)
            events += StreamEvent.ThinkingFinished
            phase = Phase.START
            return true
        }
        if (atEnd) {
            emitThinking(s)
            buf.clear()
            events += StreamEvent.ThinkingFinished
            phase = Phase.DONE
            return false
        }
        val partial = maxOf(
            partialSuffixLen(s, stops, ignoreCase = false),
            partialSuffixLen(s, THINK_CLOSES, ignoreCase = true),
        )
        val emitLen = s.length - partial
        if (emitLen > 0) {
            emitThinking(s.substring(0, emitLen))
            buf.delete(0, emitLen)
        }
        return false
    }

    private fun emitThinking(text: String) {
        if (text.isEmpty()) return
        finishPendingTools()
        thinkingTotal.append(text)
        events += StreamEvent.Thinking(text)
    }

    private fun stepAnswer(atEnd: Boolean): Boolean {
        if (buf.isEmpty()) return false
        val s = buf.toString()

        // An ordinary Markdown fence is literal answer content. Ignore tags,
        // tool-like JSON and stop markers until its closing ``` so code samples
        // are not rewritten or executed.
        if (plainFence) {
            val from = literalAnswerPrefixLen.coerceIn(0, s.length)
            val fenceClose = s.indexOf("```", from)
            if (fenceClose >= 0) {
                val after = fenceClose + 3
                emitAnswer(s.substring(0, after))
                buf.delete(0, after)
                literalAnswerPrefixLen = 0
                plainFence = false
                return buf.isNotEmpty()
            }
            if (atEnd) {
                emitAnswer(s)
                buf.clear()
                literalAnswerPrefixLen = 0
                plainFence = false
                phase = Phase.DONE
                return false
            }
            val partial = partialSuffixLen(s, listOf("```"), ignoreCase = false)
            val emitLen = s.length - partial
            if (emitLen > 0) {
                emitAnswer(s.substring(0, emitLen))
                buf.delete(0, emitLen)
                literalAnswerPrefixLen = (literalAnswerPrefixLen - emitLen).coerceAtLeast(0)
            }
            return false
        }

        val stopHit = earliestMarker(s, stops, ignoreCase = false)
        val closeHit = earliestMarker(s, THINK_CLOSES, ignoreCase = true)
        val openHit = earliestMarker(s, THINK_OPENS, ignoreCase = true)
        val candidateFrom = literalAnswerPrefixLen.coerceIn(0, s.length)
        val candidateAt = firstCandidateStart(s, candidateFrom)

        val stopAt = stopHit?.first ?: Int.MAX_VALUE
        val closeAt = closeHit?.first ?: Int.MAX_VALUE
        val openAt = openHit?.first ?: Int.MAX_VALUE
        val candAt = if (candidateAt >= 0) candidateAt else Int.MAX_VALUE

        if (stopAt != Int.MAX_VALUE && stopAt <= closeAt && stopAt <= openAt && stopAt <= candAt) {
            if (stopAt > 0) emitAnswer(s.substring(0, stopAt))
            buf.clear()
            literalAnswerPrefixLen = 0
            plainFence = false
            phase = Phase.DONE
            stopNative()
            return false
        }
        if (closeAt != Int.MAX_VALUE && closeAt <= openAt && closeAt <= candAt) {
            val hit = closeHit!!
            if (allowCloseRecovery) {
                recoverClosedThink(s, hit.first, hit.second)
                return true
            }
            if (hit.first > 0) emitAnswer(s.substring(0, hit.first))
            buf.delete(0, hit.first + hit.second)
            literalAnswerPrefixLen = 0
            return true
        }
        if (openAt != Int.MAX_VALUE && openAt <= candAt) {
            val hit = openHit!!
            if (hit.first > 0) emitAnswer(s.substring(0, hit.first))
            buf.delete(0, hit.first + hit.second)
            literalAnswerPrefixLen = 0
            plainFence = false
            allowCloseRecovery = false
            phase = Phase.THINK
            return true
        }
        if (candAt != Int.MAX_VALUE) {
            if (candAt > 0) emitAnswer(s.substring(0, candAt))
            buf.delete(0, candAt)
            literalAnswerPrefixLen = 0
            plainFence = false
            phase = Phase.CANDIDATE
            return true
        }
        if (atEnd) {
            val partial = trailingPartialStop(s)
            val safe = if (partial > 0) s.substring(0, s.length - partial) else s
            emitAnswer(safe)
            buf.clear()
            literalAnswerPrefixLen = 0
            plainFence = false
            phase = Phase.DONE
            return false
        }
        val partial = maxOf(
            partialSuffixLen(s, stops, ignoreCase = false),
            partialSuffixLen(s, THINK_CLOSES, ignoreCase = true),
            partialSuffixLen(s, THINK_OPENS, ignoreCase = true),
            partialSuffixLen(s, WRAPPER_OPEN_PREFIXES, ignoreCase = true),
            partialSuffixLen(s, listOf("```"), ignoreCase = false),
        )
        val emitLen = s.length - partial
        if (emitLen > 0) {
            emitAnswer(s.substring(0, emitLen))
            buf.delete(0, emitLen)
            literalAnswerPrefixLen = (literalAnswerPrefixLen - emitLen).coerceAtLeast(0)
        }
        return false
    }

    private fun firstCandidateStart(s: String, from: Int): Int {
        var i = from.coerceAtLeast(0)
        while (i < s.length) {
            when (s[i]) {
                '{' -> return i
                '[' -> {
                    val rest = s.length - i
                    if (rest < "[TOOL_CALLS]".length &&
                        "[TOOL_CALLS]".regionMatches(0, s, i, rest, ignoreCase = true)
                    ) {
                        return -1
                    }
                    return i
                }
                '`' -> if (s.startsWith("```", i)) return i
                '<' -> if (WRAPPER_OPEN_PREFIXES.any { it[0] == '<' && s.startsWith(it, i, ignoreCase = true) }) return i
            }
            i++
        }
        return -1
    }

    private fun recoverClosedThink(s: String, closeIdx: Int, closeLen: Int) {
        val splitAt = recoverableAnswerStart.coerceIn(0, answerTotal.length)
        val emitted = answerTotal.substring(splitAt)
        answerTotal.setLength(splitAt)
        if (emitted.isNotEmpty()) {
            if (thinkingTotal.isNotEmpty() && !thinkingTotal.last().isWhitespace()) thinkingTotal.append("\n\n")
            thinkingTotal.append(emitted)
        }
        events += StreamEvent.ThinkingRecovered(emitted)
        if (closeIdx > 0) emitThinking(s.substring(0, closeIdx))
        events += StreamEvent.ThinkingFinished
        buf.delete(0, closeIdx + closeLen)
        literalAnswerPrefixLen = 0
        plainFence = false
        allowCloseRecovery = false
        phase = Phase.START
    }

    private fun emitAnswer(text: String) {
        if (text.isEmpty()) return
        finishPendingTools()
        answerTotal.append(text)
        events += StreamEvent.Answer(text)
    }

    private fun partialSuffixLen(s: String, markers: List<String>, ignoreCase: Boolean): Int {
        var max = 0
        for (m in markers) {
            val limit = minOf(m.length - 1, s.length)
            for (len in limit downTo 1) {
                if (s.regionMatches(s.length - len, m, 0, len, ignoreCase = ignoreCase)) {
                    if (len > max) max = len
                    break
                }
            }
        }
        return max
    }

    private fun trailingPartialStop(s: String): Int = maxOf(
        partialSuffixLen(s, stops, ignoreCase = false),
        partialSuffixLen(s, THINK_CLOSES, ignoreCase = true),
        partialSuffixLen(s, THINK_OPENS, ignoreCase = true),
        partialSuffixLen(s, WRAPPER_OPEN_PREFIXES, ignoreCase = true),
    )

    private fun stepCandidate(atEnd: Boolean): Boolean {
        if (buf.isEmpty()) return false
        val decision = resolveCandidate(buf.toString(), atEnd, knownTools)
        when (decision.kind) {
            DecisionKind.Pending -> return false
            DecisionKind.NotTool -> {
                if (collectingToolCalls) {
                    stopNative()
                    buf.clear()
                    phase = Phase.DONE
                    return false
                }
                // Skip at least the rejected candidate opener so scanning can
                // continue for a later tool call in the same buffer.
                literalAnswerPrefixLen = if (decision.consumeEnd > 0) {
                    decision.consumeEnd.coerceAtMost(buf.length)
                } else {
                    1.coerceAtMost(buf.length)
                }
                plainFence = decision.literalFence
                phase = Phase.ANSWER
                return true
            }
            DecisionKind.Tool, DecisionKind.Invalid -> {
                literalAnswerPrefixLen = 0
                plainFence = false
                expectFenceClose = decision.literalFence
                recoverableAnswerStart = answerTotal.length
                allowCloseRecovery = true
                if (toolRaw == null) {
                    toolRaw = decision.raw
                } else if (decision.kind == DecisionKind.Tool && decision.raw.isNotBlank()) {
                    toolRaw = toolRaw + "\n" + decision.raw
                }
                if (decision.calls.isNotEmpty()) toolCalls = toolCalls + decision.calls
                val consumed = decision.consumeEnd.coerceIn(0, buf.length)
                buf.delete(0, consumed)
                if (stopOnToolCall) {
                    if (decision.kind == DecisionKind.Invalid) {
                        phase = Phase.DONE
                        stopNative()
                        return false
                    }
                    collectingToolCalls = true
                    phase = Phase.START
                    return buf.isNotEmpty()
                }
                finishPendingTools()
                if (decision.kind == DecisionKind.Tool) {
                    for (call in decision.calls) {
                        val id = ++toolEventId
                        pendingToolIds += id
                        events += StreamEvent.ToolStarted(id, call.name)
                    }
                } else {
                    val id = ++toolEventId
                    events += StreamEvent.ToolStarted(id, "")
                    events += StreamEvent.ToolFinished(id, failed = true)
                }
                phase = Phase.START
                return buf.isNotEmpty()
            }
        }
    }

    private fun resolveCandidate(s: String, atEnd: Boolean, knownTools: Set<String>): Decision {
        val wrapper = isWrapperOpen(s)
        val fence = s.startsWith("```")
        var jsonStart = -1

        if (fence) {
            val nl = s.indexOf('\n')
            if (nl < 0) {
                return if (atEnd) decideNonToolOrInvalid(s, atEnd, wrapper, fence, knownTools) else Decision(DecisionKind.Pending)
            }
            var k = nl + 1
            while (k < s.length && s[k].isWhitespace()) k++
            if (k >= s.length) {
                return if (atEnd) Decision(DecisionKind.NotTool, literalFence = true) else Decision(DecisionKind.Pending)
            }
            if (s[k] != '{' && s[k] != '[') {
                return Decision(DecisionKind.NotTool, consumeEnd = k, literalFence = true)
            }
            jsonStart = k
        } else {
            var from = 0
            if (s.startsWith("[TOOL_CALLS]", ignoreCase = true)) from = "[TOOL_CALLS]".length
            var k = from
            while (k < s.length && s[k] != '{' && s[k] != '[') k++
            if (k >= s.length) {
                if (wrapper) {
                    val close = IGNORED_CLOSE_TOKENS.firstOrNull { s.contains(it, ignoreCase = true) }
                    if (close != null) {
                        val idx = s.indexOf(close, ignoreCase = true)
                        return Decision(DecisionKind.Invalid, idx + close.length, s.substring(0, idx + close.length))
                    }
                    return if (atEnd) Decision(DecisionKind.Invalid, s.length, s) else Decision(DecisionKind.Pending)
                }
                return if (atEnd) Decision(DecisionKind.NotTool) else Decision(DecisionKind.Pending)
            }
            jsonStart = k
        }

        val end = balancedJsonEnd(s, jsonStart)
        if (end < 0) {
            if (!wrapper && !plausibleJsonPrefix(s, jsonStart)) {
                return Decision(DecisionKind.NotTool, consumeEnd = jsonStart, literalFence = fence)
            }
            if (!wrapper && atEnd) {
                return if (looksLikeToolCallText(s.substring(jsonStart), knownTools)) {
                    Decision(DecisionKind.Invalid, s.length, s, literalFence = fence)
                } else {
                    Decision(DecisionKind.NotTool, literalFence = fence)
                }
            }
            if (wrapper) {
                val close = IGNORED_CLOSE_TOKENS.firstOrNull { s.contains(it, ignoreCase = true) }
                if (close != null) {
                    val idx = s.indexOf(close, ignoreCase = true)
                    return Decision(DecisionKind.Invalid, idx + close.length, s.substring(0, idx + close.length))
                }
                return if (atEnd) Decision(DecisionKind.Invalid, s.length, s) else Decision(DecisionKind.Pending)
            }
            return Decision(DecisionKind.Pending)
        }

        val json = s.substring(jsonStart, end)
        val calls = parseToolCalls(json, knownTools)
        if (calls.isNotEmpty()) {
            return Decision(DecisionKind.Tool, end, s.substring(0, end), calls, literalFence = fence)
        }
        if (wrapper || looksLikeToolCallJson(json, knownTools)) {
            return Decision(DecisionKind.Invalid, end, s.substring(0, end), literalFence = fence)
        }
        return Decision(DecisionKind.NotTool, consumeEnd = end, literalFence = fence)
    }

    private fun decideNonToolOrInvalid(
        s: String,
        atEnd: Boolean,
        wrapper: Boolean,
        fence: Boolean,
        knownTools: Set<String>,
    ): Decision {
        if (wrapper) {
            val close = IGNORED_CLOSE_TOKENS.firstOrNull { s.contains(it, ignoreCase = true) }
            if (close != null) {
                val idx = s.indexOf(close, ignoreCase = true)
                return Decision(DecisionKind.Invalid, idx + close.length, s.substring(0, idx + close.length))
            }
            return Decision(DecisionKind.Invalid, s.length, s)
        }
        return if (atEnd) {
            Decision(DecisionKind.NotTool, literalFence = fence)
        } else {
            Decision(DecisionKind.Pending)
        }
    }

    private fun plausibleJsonPrefix(s: String, start: Int): Boolean {
        val first = s[start]
        var k = start + 1
        while (k < s.length && s[k].isWhitespace()) k++
        if (k >= s.length) return true
        val next = s[k]
        return if (first == '{') next == '"' || next == '}' else next == '{' || next == '[' || next == ']' || next == '"'
    }
}

// ------------------------------------------------------------ tool payloads --

internal fun parseToolCalls(raw: String, knownTools: Set<String> = DEFAULT_KNOWN_TOOLS): List<ToolCall> {
    val text = raw.trim()
    if (text.isEmpty()) return emptyList()
    val result = ArrayList<ToolCall>()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '{' || c == '[') {
            val end = balancedJsonEnd(text, i)
            if (end > i) {
                val json = text.substring(i, end)
                val parsed = runCatching {
                    if (c == '{') JSONObject(json) else JSONArray(json)
                }.getOrNull()
                when (parsed) {
                    is JSONObject -> collectToolCalls(parsed, knownTools, result)
                    is JSONArray -> {
                        for (idx in 0 until parsed.length()) {
                            when (val item = parsed.opt(idx)) {
                                is JSONObject -> collectToolCalls(item, knownTools, result)
                                is String -> runCatching { JSONObject(item) }.getOrNull()?.let { collectToolCalls(it, knownTools, result) }
                            }
                        }
                    }
                }
                i = end
                continue
            }
        }
        i++
    }
    return result
}

private fun collectToolCalls(obj: JSONObject, knownTools: Set<String>, out: MutableList<ToolCall>) {
    val nested = obj.opt("tool_calls")
    if (nested is JSONArray) {
        var any = false
        for (idx in 0 until nested.length()) {
            val item = nested.opt(idx)
            if (item is JSONObject) {
                toolCallFromObject(item, knownTools)?.let { out.add(it); any = true }
            }
        }
        if (any) return
    } else if (nested is JSONObject) {
        val call = toolCallFromObject(nested, knownTools)
        if (call != null) {
            out.add(call)
            return
        }
    }
    toolCallFromObject(obj, knownTools)?.let { out.add(it) }
}

private fun toolCallFromObject(obj: JSONObject, knownTools: Set<String>): ToolCall? {
    val fnObj = obj.optJSONObject("function")
    val fnValue = obj.opt("function")
    val fnString = (fnValue as? String)?.takeIf { it.isNotBlank() }

    var rawName: String? = null
    var args: JSONObject? = null

    if (fnObj != null) {
        rawName = firstString(fnObj, "name", "tool", "tool_name", "function")
        args = firstObjectArg(
            fnObj.opt("arguments"), fnObj.opt("args"),
            fnObj.opt("parameters"), fnObj.opt("params"), fnObj.opt("input"),
        )
        if (rawName == null) rawName = firstString(obj, "name", "tool", "tool_name")
    } else if (fnString != null) {
        rawName = fnString
    }

    if (rawName == null) {
        rawName = firstString(obj, "tool", "tool_name", "name", "function_name", "function")
    }

    val explicitToolKey = obj.has("tool") || obj.has("tool_name")
    val hasArgsKey = ARG_KEYS.any { obj.has(it) || (fnObj?.has(it) == true) }
    val standaloneName = rawName != null && fnObj == null && fnString == null && !explicitToolKey && !hasArgsKey

    if (rawName == null) {
        // Some small models emit {"getCurrentTime": {...}}.
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val known = knownTools.firstOrNull { it.equals(key, ignoreCase = true) } ?: continue
            val value = obj.opt(key)
            return ToolCall(known, objectArg(value) ?: JSONObject())
        }
        return null
    }

    val name = canonicalToolName(rawName, knownTools)
    if (name.isEmpty()) return null
    val nameIsKnown = knownTools.any { it.equals(name, ignoreCase = true) }

    if (args == null) {
        args = firstObjectArg(obj.opt("args"), obj.opt("arguments"), obj.opt("parameters"), obj.opt("params"), obj.opt("input"))
    }
    if (args == null && fnObj != null) {
        args = firstObjectArg(fnObj.opt("args"), fnObj.opt("arguments"), fnObj.opt("parameters"), fnObj.opt("params"), fnObj.opt("input"))
    }
    if (args == null) {
        val flat = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in TOOL_META_KEYS) flat.put(key, obj.opt(key))
        }
        if (flat.length() > 0) {
            if (!nameIsKnown && !explicitToolKey && !hasArgsKey) return null
            args = flat
        }
    }
    if (args == null) {
        if (standaloneName && !nameIsKnown) return null
        args = JSONObject()
    }
    return ToolCall(name, args)
}

private val ARG_KEYS = listOf("args", "arguments", "parameters", "params", "input")
private val TOOL_META_KEYS = setOf(
    "tool", "name", "function", "tool_name", "function_name", "args", "arguments",
    "parameters", "params", "input", "id", "type", "index", "tool_calls",
)

private fun firstString(obj: JSONObject, vararg names: String): String? {
    for (name in names) {
        val v = obj.opt(name)
        if (v == null || v == JSONObject.NULL) continue
        if (v is String && v.isNotBlank()) return v
        if (v is Number || v is Boolean) return v.toString()
    }
    return null
}

private fun firstObjectArg(vararg values: Any?): JSONObject? {
    for (v in values) {
        val o = objectArg(v)
        if (o != null) return o
    }
    return null
}

private fun objectArg(value: Any?): JSONObject? = when (value) {
    is JSONObject -> value
    is String -> {
        val t = value.trim()
        if (t.isEmpty()) null else runCatching { JSONObject(t) }.getOrNull()
    }
    is Map<*, *> -> runCatching { JSONObject(value) }.getOrNull()
    else -> null
}

private fun canonicalToolName(raw: String, knownTools: Set<String>): String {
    var name = raw.trim().trim('"', '\'', '`')
    if (name.isEmpty()) return ""
    var dot = name.substringAfterLast('.', "")
    if (dot.isNotEmpty()) name = dot
    var colon = name.substringAfterLast(':', "")
    if (colon.isNotEmpty() && colon.any { it.isLetter() }) name = colon
    if (name.contains('(')) name = name.substringBefore('(')
    name = name.trim()
    knownTools.firstOrNull { it.equals(name, ignoreCase = true) }?.let { return it }
    return name
}

private fun looksLikeToolCallJson(json: String, knownTools: Set<String>): Boolean {
    val value = runCatching {
        if (json.trimStart().startsWith("[")) JSONArray(json) else JSONObject(json)
    }.getOrNull()
    return when (value) {
        is JSONObject -> objectLooksToolLike(value, knownTools)
        is JSONArray -> (0 until value.length()).any { idx ->
            (value.opt(idx) as? JSONObject)?.let { objectLooksToolLike(it, knownTools) } == true
        }
        else -> false
    }
}

private fun objectLooksToolLike(obj: JSONObject, knownTools: Set<String>): Boolean {
    if (obj.opt("tool_calls") != null) return true
    val fnObj = obj.optJSONObject("function")
    if (fnObj != null) return firstString(fnObj, "name", "tool", "tool_name") != null
    val fnValue = obj.opt("function")
    if (fnValue is String && fnValue.isNotBlank()) return true
    if (obj.has("tool") || obj.has("tool_name")) return true
    val name = firstString(obj, "name")
    if (name != null) {
        if (knownTools.any { it.equals(name, ignoreCase = true) }) return true
        if (ARG_KEYS.any { obj.has(it) }) return true
    }
    val keys = obj.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (knownTools.any { it.equals(key, ignoreCase = true) }) return true
    }
    return false
}

private fun looksLikeToolCallText(text: String, knownTools: Set<String>): Boolean {
    val lower = text.lowercase(Locale.ROOT)
    if (knownTools.any { lower.contains(it.lowercase(Locale.ROOT)) }) return true
    return lower.contains("\"tool\"") || lower.contains("\"tool_name\"") ||
        lower.contains("\"function\"") || lower.contains("\"tool_calls\"") ||
        lower.contains("\"arguments\"")
}

private fun balancedJsonEnd(s: String, start: Int): Int {
    if (start >= s.length) return -1
    val opener = s[start]
    if (opener != '{' && opener != '[') return -1
    var depth = 0
    var inString = false
    var escaped = false
    for (i in start until s.length) {
        val c = s[i]
        if (inString) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
            continue
        }
        when (c) {
            '"' -> inString = true
            '{', '[' -> depth++
            '}', ']' -> {
                depth--
                if (depth == 0) return i + 1
                if (depth < 0) return -1
            }
        }
    }
    return -1
}
