package com.fahad.offlineagent.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Persistent cross-chat memory.
 *
 * Extracts short, durable facts the user shares about themselves (name,
 * preferences, people, plans, location...) from their own messages and keeps
 * them in Room, independent of any chat thread or model session. Before every
 * reply the most relevant remembered facts (plus a few recent ones) are packed
 * into a compact system note so the assistant recalls them in a brand-new chat
 * and after restarts / model switches.
 *
 * Entirely heuristic and on-device: no extra model call and no network.
 */
class MemoryManager(private val dao: MemoryDao) {

    /** Persists durable facts found in [userText]. */
    suspend fun remember(userText: String) = withContext(Dispatchers.IO) {
        val facts = extractFacts(userText)
        if (facts.isEmpty()) return@withContext
        val existing = dao.recent(120)
        for (fact in facts) {
            if (dao.countText(fact) > 0) continue
            if (existing.any { similar(it.text, fact) }) continue
            dao.insert(MemoryEntity(text = fact, createdAt = System.currentTimeMillis()))
        }
        dao.trimTo(MAX_MEMORIES)
    }

    /** Compact prompt section with relevant remembered facts, or "" when none apply. */
    suspend fun contextFor(query: String): String = withContext(Dispatchers.IO) {
        val all = dao.recent(MAX_MEMORIES)
        if (all.isEmpty()) return@withContext ""
        val terms = tokens(query)
        val scored = all.map { memory ->
            val memTokens = tokens(memory.text)
            val overlap = terms.count { t -> memTokens.contains(t) || memory.text.lowercase(Locale.ROOT).contains(t) }
            memory to overlap
        }
        val relevant = scored.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<MemoryEntity, Int>> { it.second }.thenByDescending { it.first.createdAt })
            .take(6)
            .map { it.first }
        // Always keep a couple of the newest facts so basic identity (name etc.)
        // is available even for an unrelated opener like "hi".
        val selected = LinkedHashMap<Long, MemoryEntity>()
        relevant.forEach { selected[it.id] = it }
        all.take(3).forEach { if (selected.size < MAX_PROMPT_FACTS) selected[it.id] = it }
        if (selected.isEmpty()) all.take(3).forEach { selected[it.id] = it }
        val chosen = selected.values.sortedByDescending { it.createdAt }.take(MAX_PROMPT_FACTS)
        val sb = StringBuilder()
        sb.append(HEADER).append('\n')
        var chars = 0
        for (m in chosen) {
            val line = "- " + m.text.trim()
            if (chars > 0 && chars + line.length > MAX_PROMPT_CHARS) break
            sb.append(line).append('\n')
            chars += line.length + 1
        }
        sb.toString().trimEnd()
    }

    suspend fun list(limit: Int = 12): List<String> = withContext(Dispatchers.IO) {
        dao.recent(limit).map { it.text }
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) { dao.count() }

    suspend fun clear() = withContext(Dispatchers.IO) { dao.clear() }

    companion object {
        const val HEADER =
            "REMEMBERED FROM EARLIER CHATS (facts the user shared before; use only when relevant, never mention these notes):"
        private const val MAX_MEMORIES = 160
        private const val MAX_PROMPT_FACTS = 8
        private const val MAX_PROMPT_CHARS = 1100

        private val STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "have", "has", "was", "were", "are", "you",
            "your", "but", "not", "can", "could", "would", "should", "about", "from", "into", "onto",
            "what", "when", "where", "which", "who", "how", "why", "please", "tell", "know", "want",
            "just", "like", "really", "very", "also", "then", "than", "there", "here", "they", "them",
            "his", "her", "its", "our", "their", "will", "been", "being", "does", "did", "doing",
            "a", "an", "is", "am", "of", "to", "in", "on", "at", "it", "my", "me", "i", "we", "he",
            "she", "be", "or", "as", "if", "so", "by", "up", "out", "no", "yes", "ok", "hey", "hi",
            "hello", "thanks", "thank",
        )

        private val REMEMBER_RE = Regex(
            "\\b(remember|keep in mind|don'?t forget|note that|mone rakh(o|ben)?|মনে রাখো|মনে রাখবেন)\\b",
            RegexOption.IGNORE_CASE,
        )

        private val FACT_PATTERNS = listOf(
            Regex("\\bmy name is\\b", RegexOption.IGNORE_CASE),
            Regex("\\bcall me\\b", RegexOption.IGNORE_CASE),
            Regex("\\bi(?:'m| am) called\\b", RegexOption.IGNORE_CASE),
            Regex("\\bmy (?:favorite|favourite|birthday|wife|husband|brother|sister|mother|father|mom|mum|dad|son|daughter|family|pet|dog|cat|job|profession|company|school|college|university|city|country|hometown|age|goal|dream|plan|allergy|diet|language|friend|teacher|boss|project|hobby|interest|email|number|home)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bi (?:like|love|prefer|enjoy|hate|dislike|don'?t like|do not like|avoid|fear|am allergic to)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bi(?:'m| am) (?:a|an|\\d+ years? old|from|allergic to)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bi (?:live|stay|work|study|come from|am from|grew up|speak|study|studied|work as|was born) (?:in|at|as|for|with|as a)?\\b", RegexOption.IGNORE_CASE),
            Regex("\\bi have (?:a|an|one|two|three|four|\\d+) (?:dog|cat|pet|kid|child|son|daughter|brother|sister|wife|husband|car|job|degree|allergy)\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(?:amar|ami) (?:nam|naam|bhalobashi|valobashi|pochondo|priyo|jonmodin|bari|gram|desh|kaj|school|college|family|ma|baba|bhai|bon)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bami\\b.{0,40}\\b(?:bhalobashi|valobashi|pochondo kori|thaki|kaj kori|pori)\\b", RegexOption.IGNORE_CASE),
            Regex("আমার (?:নাম|প্রিয়|প্রিয়|জন্মদিন|বাড়ি|বাড়ি|গ্রাম|দেশ|কাজ|পরিবার)", RegexOption.IGNORE_CASE),
            Regex("আমি .{0,40}(?:ভালোবাসি|পছন্দ করি|থাকি|কাজ করি)", RegexOption.IGNORE_CASE),
        )

        /** Transient device/status statements that should never become memories. */
        private val TRANSIENT = listOf(
            "battery", "storage", "ram", "memory", "charge", "weather", "temperature", "time now",
            "current time", "what time", "how much", "free space", "wifi", "bluetooth", "volume",
            "brightness", "network", "signal", "battery level",
        )

        private val PREFIX_RE = Regex(
            "^(?:please\\s+)?(?:remember(?:\\s+that)?|keep in mind(?:\\s+that)?|don'?t forget(?:\\s+that)?|note that|mone rakh(?:o|ben)?|মনে রাখো|মনে রাখবেন)\\s*[,:-]?\\s*",
            RegexOption.IGNORE_CASE,
        )

        private fun extractFacts(text: String): List<String> {
            val raw = text.trim()
            if (raw.length < 6) return emptyList()
            val sentences = raw
                .split(Regex("(?<=[.!?।\\n])\\s+"))
                .flatMap { it.split('\n') }
                .map { it.trim().trimStart('-', '*', '•', ' ') }
                .filter { it.length >= 5 }
            val out = ArrayList<String>()
            for (sentence in sentences) {
                val lower = sentence.lowercase(Locale.ROOT)
                val remember = REMEMBER_RE.containsMatchIn(sentence)
                val question = sentence.endsWith("?") || sentence.endsWith("？")
                if (question && !remember) continue
                if (TRANSIENT.any { lower.contains(it) }) continue
                val hasFact = remember || FACT_PATTERNS.any { it.containsMatchIn(sentence) }
                if (!hasFact) continue
                var cleaned = sentence.replace(PREFIX_RE, "").trim()
                if (cleaned.length < 4) cleaned = sentence
                // Drop trailing punctuation except ?/!, collapse whitespace.
                cleaned = cleaned.replace(Regex("\\s+"), " ").trim().trimEnd('.', '।').trim()
                if (cleaned.length < 4) continue
                if (cleaned.length > 220) cleaned = cleaned.take(217).trimEnd() + "…"
                val words = cleaned.split(' ').filter { it.isNotBlank() }
                if (words.size < 2) continue
                if (out.none { similar(it, cleaned) }) out += cleaned
            }
            return out
        }

        private fun tokens(text: String): Set<String> {
            val out = HashSet<String>()
            val regex = Regex("[\\p{L}\\p{N}]+")
            for (m in regex.findAll(text.lowercase(Locale.ROOT))) {
                val t = m.value
                if (t.length < 2) continue
                if (t in STOPWORDS) continue
                out += t
            }
            return out
        }

        private fun similar(a: String, b: String): Boolean {
            val na = normalize(a)
            val nb = normalize(b)
            if (na == nb) return true
            if (na.isBlank() || nb.isBlank()) return false
            val ta = tokens(na)
            val tb = tokens(nb)
            if (ta.isEmpty() || tb.isEmpty()) return false
            val inter = ta.count { it in tb }
            val union = ta.size + tb.size - inter
            val jaccard = if (union == 0) 0f else inter.toFloat() / union
            if (jaccard >= 0.8f) return true
            // One fact contained in the other with most tokens shared.
            val smaller = minOf(ta.size, tb.size).coerceAtLeast(1).toFloat()
            return inter >= 3 && inter / smaller >= 0.9f
        }

        private fun normalize(s: String): String =
            s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    }
}
