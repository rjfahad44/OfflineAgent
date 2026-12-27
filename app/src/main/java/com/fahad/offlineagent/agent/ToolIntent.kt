package com.fahad.offlineagent.agent

import java.util.Locale

/**
 * Decides whether the user's message actually asks for a phone action.
 *
 * A small on-device model cannot reliably tell "what is a timer?" from "set a
 * timer". Rather than trusting the model, we resolve intent deterministically
 * in Kotlin before a single tool is advertised or allowed to run. Tools are only
 * offered (GGUF) and only permitted to execute (both engines) when the request
 * clearly matches them; everything else is treated as normal conversation.
 *
 * `web_search` is the one exception: it is read-only, so it is offered on every
 * non-empty request and the system prompt decides when fresh/verified web
 * information is needed. Its [allows] check still requires a non-blank request.
 *
 * The rules are deliberately verb/possessive-anchored: mentioning a timer or a
 * battery in a story or a general question must NOT look like a request.
 */
internal object ToolIntent {

    private fun r(pattern: String) = Regex(pattern, setOf(RegexOption.IGNORE_CASE))

    private val rules: List<Pair<String, Regex>> = listOf(
        "getCurrentTime" to r(
            """\b(what('|’)s|what\s+is)\s+the\s+(time|date)\b""" +
                """|\bcurrent\s+(time|date)\b""" +
                """|\bwhat\s+time\s+is\s+it\b""" +
                """|\bwhat\s+day\s+is\s+(it|today)\b""" +
                """|\btoday'?s\s+date\b""" +
                """|কয়টা\s*বাজে|এখন\s*কত\s*সময়|আজকের\s*তারিখ|আজ\s*কি\s*বার"""
        ),
        "setTimer" to r(
            """\b(set|start|create|begin|make|run|put|arm|give\s+me)\b[^\n]{0,30}\b(timer|countdown|stopwatch)\b""" +
                """|\b(timer|countdown)\b[^\n]{0,20}\b(for|of|in)\b[^\n]{0,15}\d""" +
                """|\b\d+\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)\b[^\n]{0,20}\b(timer|countdown)\b""" +
                """|\bremind\s+me\s+in\s+\d""" +
                """|টাইমার\s*[^\n]{0,10}(দাও|দিও|চালু|সেট|কর)""" +
                """|[\d০-৯]+\s*(মিনিট|ঘণ্টা|সেকেন্ড)\s*(পর|পরে)"""
        ),
        "setAlarm" to r(
            """\b(set|create|make|schedule|put|turn\s+on|enable|wake\s+me(?:\s+up)?)\b[^\n]{0,30}\balarm\b""" +
                """|\bwake\s+me(?:\s+up)?\s+(at|in)\b""" +
                """|\balarm\b[^\n]{0,20}\b(at|for)\b[^\n]{0,15}\d""" +
                """|(অ্যালার্ম|অ্যালারম)\s*[^\n]{0,10}(দাও|দিও|সেট|চালু|কর)""" +
                """|\balarm\s*(dao|dio|lagao|lagabe|koro)\b"""
        ),
        "saveNote" to r(
            """\b(save|write|add|create|make|keep|record|note\s+down|jot\s+down|remember)\b[^\n]{0,40}\bnotes?\b""" +
                """|\bnote\s+down\b""" +
                """|\b(remember|memorize)\s+(that|this|to|my|the)\b""" +
                """|নোট\s*(লেখ|সেভ|কর|রাখ)|মনে\s*রাখ"""
        ),
        "searchNotes" to r(
            """\b(search|find|look\s+up|show|list|read)\b[^\n]{0,30}\bnotes?\b""" +
                """|\bwhat\s+did\s+i\s+(save|write)\b""" +
                """|\bwhat\s+notes?\s+(do\s+i\s+have|did\s+i\s+save|have\s+i\s+saved)\b""" +
                """|নোট\s*(খুঁজ|দেখা|দেখাও|বল)"""
        ),
        "openApp" to r(
            """\b(open|launch|start)\s+""" +
                """(?!(?:a|an|the|this|that|these|those|your|my|our|its|his|her|their|up|over|from|with|by|to|for|again|thinking|writing|reading|talking|explaining|speaking|source|question|ended|new|next|something|anything|it)\b)""" +
                """[\p{L}\p{N}_.]+""" +
                """|অ্যাপ\s*(খোল|চালু)|(^|\s)(খোলো|চালু\s*কর)\s*\p{L}"""
        ),
        "listApps" to r(
            """\b(list|show|see)\s+(?:me\s+)?(?:the\s+|my\s+|all\s+|installed\s+)*apps?\b""" +
                """|\b(what|which)\s+apps?\s+(?:do\s+i\s+have|are\s+(?:installed|on|available)|have\s+i\s+(?:installed|got))\b""" +
                """|\b(my|installed|available|all)\s+apps\b""" +
                """|অ্যাপ(গুলো|গুলি)?\s*(কি|লিস্ট|দেখাও)"""
        ),
        "getBatteryStatus" to r(
            """\b(my|the|phone'?s?|device'?s?|current)\s+(battery|charge)\b""" +
                """|\bbattery\s+(level|percent|percentage|status|life|remaining|left)\b""" +
                """|\bhow\s+much\s+(battery|charge)\b""" +
                """|\bhow\s+is\s+(my|the)\s+battery\b""" +
                """|\bis\s+(it|the\s+phone|my\s+phone|this\s+phone)\s+charging\b""" +
                """|\bcheck\b[^\n]{0,15}\bbattery\b""" +
                """|\b(battery|charge)\s*(koto|kto|dekhao|status)\b""" +
                """|ব্যাটারি\s*[^\n]{0,10}(কত|চার্জ\s*(কত|আছে|হচ্ছে)|স্ট্যাটাস|লেভেল|দেখাও)"""
        ),
        "getStorageInfo" to r(
            """\b(free|available|internal|my|current)\s+(storage|space|memory)\b""" +
                """|\bstorage\s+(space|info|status|left|available|free|remaining)\b""" +
                """|\bhow\s+much\s+(storage|space|memory)\b""" +
                """|\b(disk\s+space|space\s+left|memory\s+left|free\s+space)\b""" +
                """|\bstorage\s*(koto|kto|dekhao|status)\b""" +
                """|স্টোরেজ\s*[^\n]{0,10}(কত|আছে|জায়গা|দেখাও|স্ট্যাটাস)""" +
                """|জায়গা\s*(কত|আছে)|মেমরি\s*(কত|আছে|ফাঁকা)"""
        ),
        "copyText" to r(
            """(^|\n)\s*(please\s+)?copy\b""" +
                """|\b(can|could|would|will)\s+you\s+(please\s+)?copy\b""" +
                """|\bcopy\b[^\n]{0,80}\bclipboard\b""" +
                """|\bput\b[^\n]{0,30}\bclipboard\b""" +
                """|কপি\s*(কর|করে|দাও|দিও)"""
        ),
        "sum" to r(
            """\b(sum|add|add\s+up|total)\b[^\n]{0,20}\d[\s,]*(?:and|plus|with|\+)[\s,]*\d""" +
                """|\d[\s]*(?:[+*/×÷]|\s-\s)[\s]*\d""" +
                """|\b(calculate|compute|what\s+is|what'?s|whats|solve|how\s+much\s+is)\b[^\n]{0,20}\d[\s]*(?:[+*/×÷]|\s-\s)""" +
                """|\b(sum|total)\s+of\b[^\n]{0,20}\d""" +
                """|যোগ\s*(কর|ফল)|\d+\s*(?:[+*/×÷]|-\s)\s*\d+"""
        ),
    )

    /**
     * Informational phrasings ("How do I set a timer?", "Tell me about…") must
     * never trigger a side-effecting tool, even though they mention the tool's
     * vocabulary. Read-only status tools are exempt (e.g. "What is my battery?").
     */
    private val informationalStart = r(
        """^\s*(how\s+(do|does|can|could|would|should|to)|why\b|what\s+is\b|what\s+are\b|""" +
            """what\s+happens\b|explain\b|tell\s+me\s+about\b|describe\b|define\b|""" +
            """if\b|suppose\b|imagine\b|pretend\b)"""
    )

    private val actionTools = setOf("setTimer", "setAlarm", "saveNote", "openApp", "copyText")

    /** Creative writing that merely mentions tools must not execute them. */
    private val creativeMention = r(
        """\b(story|stories|poem|essay|joke|lyrics|song|fiction|hypothetical|roleplay)\b"""
    )

    /** Names of the tools allowed for the user's message. */
    fun allowedTools(text: String): Set<String> {
        val normalized = text.trim()
        if (normalized.isEmpty()) return emptySet()
        val noSideEffects = informationalStart.containsMatchIn(normalized) ||
            creativeMention.containsMatchIn(normalized)
        val matched = rules.asSequence()
            .filter { (_, pattern) -> pattern.containsMatchIn(normalized) }
            .filter { (name, _) -> !(noSideEffects && name in actionTools) }
            .map { it.first }
            .toSet()
        // web_search is read-only and the model decides from the system prompt
        // when it needs fresh/verified information, so offer it on every turn.
        return matched + WEB_SEARCH
    }

    /**
     * True when [tool] may run for [request]. Called at execution time as a
     * second line of defence: even if a model emits a tool call out of nowhere,
     * the side effect only happens when the user asked for it.
     */
    fun allows(tool: String, request: String): Boolean {
        if (request.isBlank()) return false
        val normalizedTool = tool.trim()
        val allowed = allowedTools(request)
        if (normalizedTool in allowed) return true
        // Models sometimes answer with the snake_case / lower-case variant.
        return allowed.any { it.equals(normalizedTool, ignoreCase = true) }
    }

    private const val WEB_SEARCH = "web_search"

    /** Human-readable list used in error messages handed back to the model. */
    fun describe(tools: Set<String>): String =
        tools.sorted().joinToString(", ").lowercase(Locale.US)
}
