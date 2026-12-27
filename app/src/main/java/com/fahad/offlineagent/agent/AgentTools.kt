package com.fahad.offlineagent.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import com.fahad.offlineagent.data.NoteDao
import com.fahad.offlineagent.data.NoteEntity
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Everything the agent can DO. Each method is exposed to the model as a tool.
 * Rules: validate every argument (a small model can hallucinate them),
 * keep results small (they cost context tokens), return Map for structured data.
 *
 * These run on LiteRT-LM's own background thread, so blocking Android calls and
 * the blocking Room DAO are fine here — never touch the UI from these methods.
 *
 * Every tool is gated by [ToolIntent]: the model may only perform an action the
 * user actually asked for in the current turn. LiteRT-LM calls tools
 * automatically, so this guard is the only thing standing between a chatty model
 * and an unwanted alarm.
 */
class AgentTools(
    private val context: Context,
    private val notes: NoteDao,
) : ToolSet {

    private val webSearch = WebSearchClient(context)

    /** The user message the model is currently answering. Set by [AgentEngine]. */
    @Volatile
    private var activeRequest: String = ""

    /** True when app-side pre-search already supplied web results for this message. */
    @Volatile
    private var webResultsProvided: Boolean = false

    fun beginRequest(text: String, webResultsProvided: Boolean = false) {
        activeRequest = text
        this.webResultsProvided = webResultsProvided
    }

    private fun blocked(tool: String): Map<String, Any>? =
        if (ToolIntent.allows(tool, activeRequest)) {
            null
        } else {
            mapOf(
                "error" to "The user did not ask for '$tool'. Answer the message directly in plain text " +
                    "without calling any tool.",
            )
        }

    // ---- Time & reminders -------------------------------------------------

    @Tool(description = "Get the current local date and time")
    fun getCurrentTime(): Map<String, Any> {
        blocked("getCurrentTime")?.let { return it }
        return mapOf(
            "datetime" to ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            "timezone" to ZoneId.systemDefault().id,
        )
    }

    @Tool(description = "Start a countdown timer on the phone")
    fun setTimer(
        @ToolParam(description = "Duration in seconds, between 1 and 86400") seconds: Int,
        @ToolParam(description = "Short label for the timer. Default: Timer") label: String = "Timer",
    ): Map<String, Any> {
        blocked("setTimer")?.let { return it }
        if (seconds !in 1..86_400) return mapOf("error" to "seconds must be 1..86400")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.take(40))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent); mapOf<String, Any>("status" to "timer started") }
            .getOrElse { mapOf("error" to "No clock app available") }
    }

    @Tool(description = "Set a one-time alarm clock at a given hour and minute")
    fun setAlarm(
        @ToolParam(description = "Hour of the day in 24-hour format, 0..23") hour: Int,
        @ToolParam(description = "Minute, 0..59") minute: Int,
        @ToolParam(description = "Short label shown on the alarm") label: String = "Alarm",
    ): Map<String, Any> {
        blocked("setAlarm")?.let { return it }
        if (hour !in 0..23) return mapOf("error" to "hour must be 0..23")
        if (minute !in 0..59) return mapOf("error" to "minute must be 0..59")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label.take(40))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            putExtra(AlarmClock.EXTRA_VIBRATE, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            mapOf<String, Any>("status" to "alarm set for %02d:%02d".format(hour, minute))
        }.getOrElse { mapOf("error" to "No clock app available") }
    }

    // ---- Notes ------------------------------------------------------------

    @Tool(description = "Save a short note for the user")
    fun saveNote(
        @ToolParam(description = "The note text to save") text: String,
    ): Map<String, Any> {
        blocked("saveNote")?.let { return it }
        val clean = text.trim().take(500)
        if (clean.isEmpty()) return mapOf("error" to "Empty note")
        notes.insert(NoteEntity(text = clean, createdAt = System.currentTimeMillis()))
        return mapOf("status" to "saved")
    }

    @Tool(description = "Search the user's saved notes by keyword")
    fun searchNotes(
        @ToolParam(description = "A single keyword to look for") query: String,
    ): Map<String, Any> {
        blocked("searchNotes")?.let { return it }
        val found = notes.search(query.trim().take(60)).map { it.text.take(200) }
        return mapOf("count" to found.size, "notes" to found)
    }

    // ---- Web --------------------------------------------------------------

    @Tool(description = "Search the web for current information; returns top results with title, URL and snippet")
    fun web_search(
        @ToolParam(description = "Short web search query, e.g. latest technology news") query: String,
    ): Map<String, Any> {
        if (webResultsProvided) {
            return mapOf(
                "status" to "LIVE WEB RESULTS were already provided in the prompt for this message. " +
                    "Use them to answer instead of searching again.",
            )
        }
        blocked("web_search")?.let { return it }
        return webSearch.search(query)
    }

    // ---- Math -------------------------------------------------------------

    @Tool(description = "Add up a list of numbers")
    fun sum(
        @ToolParam(description = "The numbers to add") numbers: List<Double>,
    ): Map<String, Any> {
        blocked("sum")?.let { return it }
        return mapOf("result" to numbers.take(1000).sum())
    }

    // ---- Device actions & status -----------------------------------------

    @Tool(description = "List the user's launchable installed apps as 'label (package)' strings")
    fun listApps(): Map<String, Any> {
        blocked("listApps")?.let { return it }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
            .take(80)
            .map { "${it.loadLabel(pm)} (${it.activityInfo.packageName})" }
        return mapOf("count" to apps.size, "apps" to apps)
    }

    @Tool(description = "Open an installed app by its package name, e.g. com.android.chrome")
    fun openApp(
        @ToolParam(description = "Package name of the app to launch") packageName: String,
    ): Map<String, Any> {
        blocked("openApp")?.let { return it }
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return mapOf("error" to "Empty package name")
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return mapOf("error" to "No launchable app for $pkg")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            mapOf<String, Any>("status" to "opened $pkg")
        }.getOrElse { mapOf("error" to "Could not launch $pkg") }
    }

    @Tool(description = "Read the phone battery level in percent and whether it is charging")
    fun getBatteryStatus(): Map<String, Any> {
        blocked("getBatteryStatus")?.let { return it }
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val percent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return mapOf(
            "percent" to percent,
            "charging" to bm.isCharging,
        )
    }

    @Tool(description = "Read internal storage free and total size in megabytes")
    fun getStorageInfo(): Map<String, Any> {
        blocked("getStorageInfo")?.let { return it }
        val stat = StatFs(Environment.getDataDirectory().path)
        val availMb = (stat.availableBytes / (1024.0 * 1024.0)).toLong()
        val totalMb = (stat.totalBytes / (1024.0 * 1024.0)).toLong()
        return mapOf("availableMb" to availMb, "totalMb" to totalMb)
    }

    @Tool(description = "Copy text to the system clipboard so the user can paste it")
    fun copyText(
        @ToolParam(description = "Text to place on the clipboard") text: String,
    ): Map<String, Any> {
        blocked("copyText")?.let { return it }
        val clean = text.trim()
        if (clean.isEmpty()) return mapOf("error" to "Nothing to copy")
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("offline-agent", clean.take(2000)))
        return mapOf("status" to "copied", "chars" to clean.length)
    }
}
