package com.fahad.offlineagent.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Perform offline search over local Room DB notes and persistent memories.
 *
 * Used when the device is offline or when the user explicitly asks about their notes
 * or personal information ("what notes do I have", "find X in notes", "amar note e ki ache").
 */
class LocalSearchManager(
    private val noteDao: NoteDao,
    private val memoryManager: MemoryManager,
) {

    /**
     * Searches local notes and memories for [rawQuery].
     * Returns a formatted prompt context block or null if nothing relevant was found.
     */
    suspend fun searchLocal(rawQuery: String): String? = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return@withContext null

        val keywords = extractSearchTerms(query)
        val matchingNotes = ArrayList<NoteEntity>()

        if (keywords.isNotEmpty()) {
            val seenIds = HashSet<Long>()
            for (term in keywords) {
                if (term.length >= 2) {
                    val notes = noteDao.search(term)
                    for (n in notes) {
                        if (seenIds.add(n.id)) {
                            matchingNotes += n
                        }
                    }
                }
            }
        }

        // If no keyword match found, check recent notes
        if (matchingNotes.isEmpty() && isExplicitNoteQuery(query)) {
            matchingNotes.addAll(noteDao.listAll().take(5))
        }

        val memoryContext = memoryManager.contextFor(query)

        if (matchingNotes.isEmpty() && memoryContext.isBlank()) {
            return@withContext null
        }

        return@withContext buildString {
            appendLine("LOCAL KNOWLEDGE & SEARCH RESULTS (Searched on-device notes & memories):")
            if (matchingNotes.isNotEmpty()) {
                appendLine("Saved Notes:")
                matchingNotes.take(4).forEachIndexed { idx, note ->
                    val snippet = note.text.trim().replace("\n", " ").take(180)
                    append("${idx + 1}. \"$snippet\"\n")
                }
            }
            if (memoryContext.isNotBlank()) {
                appendLine()
                appendLine(memoryContext)
            }
            appendLine("Source: On-Device Local Database")
        }.trimEnd()
    }

    private fun isExplicitNoteQuery(query: String): Boolean {
        val lower = query.lowercase(Locale.ROOT)
        return lower.contains("note") || lower.contains("notes") ||
            lower.contains("নোট") || lower.contains("নোটস") ||
            lower.contains("লিপি") || lower.contains("মনে রাখো")
    }

    private fun extractSearchTerms(query: String): List<String> {
        val stopWords = setOf(
            "the", "a", "an", "is", "in", "it", "of", "or", "and", "to", "for", "with",
            "search", "find", "notes", "note", "my", "me", "show", "what", "which",
            "খুঁজে", "সার্চ", "দেখাও", "নোট", "নোটস", "আমার", "কী", "কি", "আছে", "বল",
        )
        val regex = Regex("[\\p{L}\\p{N}]+")
        return regex.findAll(query.lowercase(Locale.ROOT))
            .map { it.value }
            .filter { it.length >= 2 && it !in stopWords }
            .toList()
    }
}
