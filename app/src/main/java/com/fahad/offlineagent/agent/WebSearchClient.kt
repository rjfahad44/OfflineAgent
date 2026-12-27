package com.fahad.offlineagent.agent

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.text.Html
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.time.LocalDate
import java.util.Locale

/**
 * Keyless, best-effort web search backed by DuckDuckGo's HTML endpoints.
 *
 * Only called when the model invokes the `web_search` tool, so ordinary chat
 * stays local. Results are intentionally small (top few results, short
 * snippets): they are packed into the model's prompt and token context is
 * scarce on a phone. Blocking network work happens on the tool-calling thread
 * (LiteRT-LM's tool thread / GGUF's IO dispatcher), never on the main thread.
 */
internal class WebSearchClient(context: Context) {

    private val appContext = context.applicationContext

    fun search(rawQuery: String): Map<String, Any> {
        val query = rawQuery.trim().replace(WHITESPACE, " ").take(MAX_QUERY_CHARS)
        if (query.isEmpty()) return mapOf("error" to "Empty search query.")
        if (!isOnline()) {
            return mapOf("error" to "The phone is offline, so web search is unavailable.")
        }

        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        var lastError: String? = null
        var sawEmpty = false
        for (endpoint in ENDPOINTS) {
            try {
                val body = fetch("$endpoint?q=$encoded")
                val results = parseResults(body)
                if (results.isNotEmpty()) {
                    return mapOf(
                        "query" to query,
                        "source" to "DuckDuckGo",
                        "currentDate" to LocalDate.now().toString(),
                        "results" to results,
                    )
                }
                sawEmpty = true
            } catch (e: IOException) {
                lastError = when (e) {
                    is SocketTimeoutException -> "Web search timed out. Check the internet connection and try again."
                    is UnknownHostException -> "Web search failed: no internet connection."
                    is HttpStatusException -> "Search service returned HTTP ${e.code}."
                    else -> "Web search failed: ${e.message ?: "network error"}."
                }
            } catch (e: Exception) {
                lastError = "Web search failed: ${e.message ?: e.javaClass.simpleName}."
            }
        }
        if (lastError != null && !sawEmpty) return mapOf("error" to lastError)
        return mapOf(
            "query" to query,
            "source" to "DuckDuckGo",
            "currentDate" to LocalDate.now().toString(),
            "results" to emptyList<Map<String, String>>(),
        )
    }

    private fun isOnline(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun fetch(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9,bn;q=0.8")
            val code = connection.responseCode
            if (code !in 200..299) throw HttpStatusException(code)
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val out = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    out.append(buffer, 0, read)
                    if (out.length >= MAX_RESPONSE_CHARS) break
                }
                out.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun parseResults(html: String): List<Map<String, String>> {
        val events = ArrayList<Pair<Int, Any>>()
        for (match in TITLE_ANCHOR_REGEX.findAll(html)) {
            val attrs = match.groupValues[1]
            val rawHref = HREF_ATTR_REGEX.find(attrs)?.groupValues?.get(1).orEmpty()
            val url = resolveUrl(rawHref) ?: continue
            val title = cleanText(match.groupValues[2]).take(MAX_TITLE_CHARS)
            if (title.isNotEmpty()) events += match.range.first to MutableResult(title, url.take(MAX_URL_CHARS))
        }
        for (match in SNIPPET_ANCHOR_REGEX.findAll(html)) {
            val snippet = cleanText(match.groupValues[1]).take(MAX_SNIPPET_CHARS)
            if (snippet.isNotEmpty()) events += match.range.first to snippet
        }
        for (match in SNIPPET_CELL_REGEX.findAll(html)) {
            val snippet = cleanText(match.groupValues[1]).take(MAX_SNIPPET_CHARS)
            if (snippet.isNotEmpty()) events += match.range.first to snippet
        }
        events.sortBy { it.first }

        val parsed = ArrayList<MutableResult>()
        for ((_, value) in events) {
            when (value) {
                is MutableResult -> if (parsed.none { it.url == value.url }) parsed += value
                is String -> parsed.lastOrNull()?.let { last ->
                    if (last.snippet.isEmpty()) last.snippet = value
                }
            }
        }
        return parsed.take(MAX_RESULTS).map { result ->
            linkedMapOf(
                "title" to result.title,
                "url" to result.url,
                "snippet" to result.snippet,
            )
        }
    }

    /** Converts DuckDuckGo's `/l/?uddg=...` redirect links into the real target URL. */
    private fun resolveUrl(rawHref: String): String? {
        var href = rawHref.replace("&amp;", "&").trim()
        if (href.isEmpty()) return null
        if (href.startsWith("//")) href = "https:$href"
        var uri = Uri.parse(href)
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (isDuckDuckGoHost(host) && uri.path?.startsWith("/l/") == true) {
            val target = uri.getQueryParameter("uddg") ?: return null
            href = if (target.startsWith("//")) "https:$target" else target
            uri = Uri.parse(href)
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val targetHost = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (targetHost.isEmpty()) return null
        if (isDuckDuckGoHost(targetHost) && uri.path?.startsWith("/y.js") == true) return null
        if (isDuckDuckGoHost(targetHost) && uri.path?.startsWith("/l/") == true) return null
        return href
    }

    private fun cleanText(raw: String): String {
        val plain = raw.replace(TAG_REGEX, " ").replace('\u00A0', ' ')
        val decoded = Html.fromHtml(plain, Html.FROM_HTML_MODE_LEGACY).toString()
        return decoded.replace(WHITESPACE, " ").trim()
    }

    private fun isDuckDuckGoHost(host: String): Boolean =
        host == "duckduckgo.com" || host.endsWith(".duckduckgo.com")

    private data class MutableResult(
        val title: String,
        val url: String,
        var snippet: String = "",
    )

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")

    private companion object {
        const val CONNECT_TIMEOUT_MS = 6_000
        const val READ_TIMEOUT_MS = 8_000
        const val MAX_QUERY_CHARS = 300
        const val MAX_RESULTS = 4
        const val MAX_TITLE_CHARS = 140
        const val MAX_URL_CHARS = 220
        const val MAX_SNIPPET_CHARS = 240
        const val MAX_RESPONSE_CHARS = 500_000

        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

        val ENDPOINTS = listOf(
            "https://html.duckduckgo.com/html/",
            "https://lite.duckduckgo.com/lite/",
        )

        val WHITESPACE = Regex("""\s+""")
        val TAG_REGEX = Regex("""<[^>]+>""")
        val TITLE_ANCHOR_REGEX = Regex(
            """<a\b([^>]*\bclass\s*=\s*["'][^"']*(?:result__a|result-link)[^"']*["'][^>]*)>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val SNIPPET_ANCHOR_REGEX = Regex(
            """<a\b[^>]*\bclass\s*=\s*["'][^"']*result__snippet[^"']*["'][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val SNIPPET_CELL_REGEX = Regex(
            """<td\b[^>]*\bclass\s*=\s*["'][^"']*result-snippet[^"']*["'][^>]*>(.*?)</td>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val HREF_ATTR_REGEX = Regex("""href\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    }
}
