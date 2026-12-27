package com.fahad.offlineagent.agent

import org.json.JSONArray
import org.json.JSONObject

/** A tool invocation decoded from the model's JSON reply. */
internal data class ToolCall(val name: String, val args: JSONObject)

/**
 * Tool bridge for GGUF models. llama.cpp has no built-in tool calling, so the
 * tool list is described in the system prompt and the model answers with a
 * small JSON object. [GgufToolbox] executes that call against the same
 * [AgentTools] methods LiteRT-LM exposes via `@Tool`.
 *
 * Only tools the user actually asked for are described to the model
 * ([promptSection]), except read-only `web_search`, which is always listed so
 * the model can decide when it needs fresh information. [execute] still refuses
 * any tool outside that set. A model that hallucinates a tool call during
 * normal conversation therefore cannot change anything on the phone.
 */
internal class GgufToolbox(private val tools: AgentTools) {

    private data class ToolParamSpec(
        val name: String,
        val type: String,
        val description: String,
        val optional: Boolean = false,
    )

    private data class ToolSpec(
        val name: String,
        val description: String,
        val params: List<ToolParamSpec>,
        val invoke: (JSONObject) -> Any?,
    )

    private val specs: List<ToolSpec> = listOf(
        ToolSpec(
            "getCurrentTime",
            "Get the current local date and time",
            emptyList(),
        ) { tools.getCurrentTime() },
        ToolSpec(
            "setTimer",
            "Start a countdown timer on the phone",
            listOf(
                ToolParamSpec("seconds", "integer", "Duration in seconds, between 1 and 86400"),
                ToolParamSpec("label", "string", "Short label for the timer. Default: Timer", optional = true),
            ),
        ) { args -> tools.setTimer(args.reqInt("seconds"), args.argString("label").ifBlank { "Timer" }) },
        ToolSpec(
            "setAlarm",
            "Set a one-time alarm clock at a given hour and minute",
            listOf(
                ToolParamSpec("hour", "integer", "Hour of the day in 24-hour format, 0..23"),
                ToolParamSpec("minute", "integer", "Minute, 0..59"),
                ToolParamSpec("label", "string", "Short label shown on the alarm", optional = true),
            ),
        ) { args ->
            tools.setAlarm(
                args.reqInt("hour"),
                args.reqInt("minute"),
                args.argString("label").ifBlank { "Alarm" },
            )
        },
        ToolSpec(
            "saveNote",
            "Save a short note for the user",
            listOf(ToolParamSpec("text", "string", "The note text to save")),
        ) { args -> tools.saveNote(args.reqString("text")) },
        ToolSpec(
            "searchNotes",
            "Search the user's saved notes by keyword",
            listOf(ToolParamSpec("query", "string", "A single keyword to look for")),
        ) { args -> tools.searchNotes(args.reqString("query")) },
        ToolSpec(
            "web_search",
            "Search the web for current information; returns top results with title, URL and snippet",
            listOf(ToolParamSpec("query", "string", "Short web search query")),
        ) { args -> tools.web_search(args.reqString("query")) },
        ToolSpec(
            "sum",
            "Add up a list of numbers",
            listOf(ToolParamSpec("numbers", "number[]", "The numbers to add")),
        ) { args -> tools.sum(args.reqDoubleList("numbers")) },
        ToolSpec(
            "listApps",
            "List the user's launchable installed apps as 'label (package)' strings",
            emptyList(),
        ) { tools.listApps() },
        ToolSpec(
            "openApp",
            "Open an installed app by its package name, e.g. com.android.chrome",
            listOf(ToolParamSpec("packageName", "string", "Package name of the app to launch")),
        ) { args -> tools.openApp(args.reqString("packageName")) },
        ToolSpec(
            "getBatteryStatus",
            "Read the phone battery level in percent and whether it is charging",
            emptyList(),
        ) { tools.getBatteryStatus() },
        ToolSpec(
            "getStorageInfo",
            "Read internal storage free and total size in megabytes",
            emptyList(),
        ) { tools.getStorageInfo() },
        ToolSpec(
            "copyText",
            "Copy text to the system clipboard so the user can paste it",
            listOf(ToolParamSpec("text", "string", "Text to place on the clipboard")),
        ) { args -> tools.copyText(args.reqString("text")) },
    )

    private val byName: Map<String, ToolSpec> = specs.associateBy { it.name }

    /** Names accepted by [execute]; used by the stream parser to spot tool-like JSON. */
    val knownToolNames: Set<String> get() = byName.keys

    /**
     * Tool instructions for the model. Returns an empty string when the user's
     * message did not ask for any action — in that case the model is not told
     * about tools at all and simply answers.
     */
    fun promptSection(allowed: Set<String>): String {
        if (allowed.isEmpty()) return ""
        val offered = specs.filter { spec -> allowed.any { it.equals(spec.name, ignoreCase = true) } }
        if (offered.isEmpty()) return ""
        val hasWebSearch = offered.any { it.name == "web_search" }
        val hasActionTools = offered.any { it.name != "web_search" }
        return buildString {
            appendLine("TOOL USE")
            if (hasActionTools) {
                appendLine("The user asked for an action that one of these tools performs.")
                if (hasWebSearch) {
                    appendLine("Use web_search only if the request also needs current or verified online information.")
                }
            } else {
                appendLine("You may call web_search only when the request needs current or verified online information (news, prices, weather, scores, recent events, or facts you are unsure of). For normal conversation, answer directly in plain text without calling a tool.")
            }
            appendLine("To call a tool, reply with ONLY one JSON object and nothing else, in this exact shape:")
            appendLine("""{"tool":"<name>","args":{...}}""")
            appendLine("Do not wrap the JSON in markdown. After you send it you will receive a message starting with TOOL RESULT; use that result to answer the user. Do not call a tool that is not listed here.")
            appendLine("Available tools for this request:")
            for (spec in offered) {
                if (spec.params.isEmpty()) {
                    appendLine("- ${spec.name}(): ${spec.description}")
                } else {
                    val params = spec.params.joinToString("; ") { p ->
                        val opt = if (p.optional) " (optional)" else ""
                        "\"${p.name}\": ${p.type}$opt — ${p.description}"
                    }
                    appendLine("- ${spec.name}($params): ${spec.description}")
                }
            }
        }.trimEnd()
    }

    /** Executes [call] and returns a compact JSON/text result for the model. */
    fun execute(call: ToolCall, request: String): String {
        val spec = byName[call.name]
            ?: return errorJson(
                "Unknown tool '${call.name}'. Available tools: ${specs.joinToString(", ") { it.name }}"
            )
        if (!ToolIntent.allows(spec.name, request)) {
            return errorJson(
                "Tool '${spec.name}' was not requested by the user. Answer the message directly " +
                    "in plain text without calling any tool."
            )
        }
        return try {
            val result = spec.invoke(call.args)
            val encoded = when (result) {
                null -> "null"
                is String -> JSONObject.quote(result)
                is Map<*, *> -> JSONObject(result).toString()
                is List<*> -> JSONArray(result as Collection<*>).toString()
                is Number, is Boolean -> result.toString()
                else -> JSONObject.quote(result.toString())
            }
            if (encoded.length > MAX_RESULT_CHARS) encoded.take(MAX_RESULT_CHARS) else encoded
        } catch (e: Exception) {
            errorJson("Tool '${call.name}' failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun errorJson(message: String): String =
        JSONObject(mapOf("error" to message)).toString()

    companion object {
        private const val MAX_RESULT_CHARS = 3000
    }
}

private fun JSONObject.reqInt(name: String): Int {
    val v = opt(name)
    if (v == null || v == JSONObject.NULL) error("Missing argument '$name'")
    return when (v) {
        is Number -> v.toInt()
        is String -> v.trim().toIntOrNull() ?: error("Argument '$name' must be an integer")
        else -> error("Argument '$name' must be an integer")
    }
}

private fun JSONObject.reqString(name: String): String {
    val v = opt(name)
    if (v == null || v == JSONObject.NULL) error("Missing argument '$name'")
    return when (v) {
        is String -> v
        is Number, is Boolean -> v.toString()
        else -> v.toString()
    }
}

private fun JSONObject.argString(name: String): String {
    val v = opt(name)
    if (v == null || v == JSONObject.NULL) return ""
    return v.toString()
}

private fun JSONObject.reqDoubleList(name: String): List<Double> {
    val v = opt(name)
    if (v == null || v == JSONObject.NULL) error("Missing argument '$name'")
    fun toDouble(x: Any?): Double = when (x) {
        is Number -> x.toDouble()
        is String -> x.trim().toDoubleOrNull() ?: error("Argument '$name' must contain only numbers")
        else -> error("Argument '$name' must contain only numbers")
    }
    return when (v) {
        is JSONArray -> (0 until v.length()).map { toDouble(v.opt(it)) }
        is Collection<*> -> v.map { toDouble(it) }
        is String -> v.trim().trim('[', ']').split(',', ' ', ';', '\n')
            .filter { it.isNotBlank() }
            .map { it.trim().toDoubleOrNull() ?: error("Argument '$name' must contain only numbers") }
        is Number -> listOf(v.toDouble())
        else -> error("Argument '$name' must be an array of numbers")
    }
}
