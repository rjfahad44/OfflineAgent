package com.fahad.offlineagent.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** A model file the user added to the app (imported or downloaded). */
data class StoredModel(
    val id: String,
    val name: String,
    val format: ModelFormat,
    val fileName: String,
    val sizeBytes: Long,
    val addedAt: Long,
    /** GGUF only: optional multimodal projector (mmproj) that enables image input. */
    val mmprojFileName: String? = null,
)

/**
 * Keeps the user's model library in app-private storage. Every model the user
 * imports or downloads is kept (each file is named after a stable id) so the
 * previously added models stay listed and can be switched without picking the
 * file again. The active model is remembered in [SettingsStore].
 *
 * Older installs that only have fixed `model.litertlm` / `model.gguf` files are
 * migrated into the library on first read.
 */
class ModelStore(private val context: Context) {
    private val appContext = context.applicationContext
    private val dir: File get() = File(appContext.filesDir, "models").apply { mkdirs() }
    private val prefs get() = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    @Volatile
    private var cache: List<StoredModel>? = null

    fun fileFor(model: StoredModel): File = File(dir, model.fileName)

    /** The vision projector attached to [model], if any and still present. */
    fun mmprojFileFor(model: StoredModel): File? {
        val name = model.mmprojFileName?.takeIf { it.isNotBlank() } ?: return null
        val file = File(dir, name)
        return file.takeIf { it.exists() && it.length() > 0 }
    }

    /** All added models, newest first. Entries whose file is gone are dropped. */
    fun list(): List<StoredModel> = synchronized(lock) { loadLocked() }

    fun find(id: String): StoredModel? = list().firstOrNull { it.id == id }

    /**
     * Picks the active model: the remembered [modelId] when it still exists,
     * otherwise the newest model of [preferredFormat], otherwise any model.
     */
    fun resolveActive(modelId: String?, preferredFormat: ModelFormat): StoredModel? {
        val all = list()
        if (all.isEmpty()) return null
        if (modelId != null) all.firstOrNull { it.id == modelId }?.let { return it }
        return all.filter { it.format == preferredFormat }.maxByOrNull { it.addedAt }
            ?: all.maxByOrNull { it.addedAt }
    }

    private fun loadLocked(): List<StoredModel> {
        cache?.let { return it }
        val stored = readRegistry().toMutableList()
        var changed = false
        // Migrate the old fixed-name slots into the library.
        for (format in ModelFormat.entries) {
            val legacy = File(dir, format.fileName)
            if (!legacy.exists() || legacy.length() <= 0L) continue
            if (stored.any { it.fileName == format.fileName }) continue
            val id = "legacy-${format.name.lowercase(Locale.US)}"
            if (stored.any { it.id == id }) continue
            stored += StoredModel(
                id = id,
                name = format.fileName,
                format = format,
                fileName = format.fileName,
                sizeBytes = legacy.length(),
                addedAt = legacy.lastModified(),
            )
            changed = true
        }
        val valid = stored
            .filter { it.fileName.isNotBlank() && fileFor(it).let { f -> f.exists() && f.length() > 0 } }
            .sortedByDescending { it.addedAt }
        if (changed || valid != stored) writeRegistry(valid)
        cache = valid
        return valid
    }

    private fun readRegistry(): List<StoredModel> {
        val raw = prefs.getString(KEY_MODELS, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<StoredModel>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
            val format = runCatching { ModelFormat.valueOf(o.optString("format")) }.getOrNull() ?: continue
            val fileName = o.optString("fileName").takeIf { it.isNotBlank() } ?: continue
            val name = o.optString("name").takeIf { it.isNotBlank() } ?: fileName
            out += StoredModel(
                id = id,
                name = name,
                format = format,
                fileName = fileName,
                sizeBytes = o.optLong("sizeBytes", 0L).coerceAtLeast(0L),
                addedAt = o.optLong("addedAt", 0L),
                // org.json turns JSON null into the string "null" via optString,
                // so check isNull explicitly before reading the projector name.
                mmprojFileName = if (o.isNull("mmprojFileName")) {
                    null
                } else {
                    o.optString("mmprojFileName").takeIf { it.isNotBlank() }
                },
            )
        }
        return out
    }

    private fun writeRegistry(models: List<StoredModel>) {
        val array = JSONArray()
        for (m in models) {
            array.put(
                JSONObject()
                    .put("id", m.id)
                    .put("name", m.name)
                    .put("format", m.format.name)
                    .put("fileName", m.fileName)
                    .put("sizeBytes", m.sizeBytes)
                    .put("addedAt", m.addedAt)
                    .put("mmprojFileName", m.mmprojFileName ?: JSONObject.NULL)
            )
        }
        prefs.edit().putString(KEY_MODELS, array.toString()).apply()
    }

    private fun nextIdLocked(existing: List<StoredModel>): String {
        val base = "m" + System.currentTimeMillis().toString(36)
        var id = base
        var n = 1
        while (existing.any { it.id == id }) id = "$base-${n++}"
        return id
    }

    /** Removes the model from the library and deletes its file. */
    fun delete(model: StoredModel) {
        synchronized(lock) {
            val current = loadLocked()
            val entry = current.firstOrNull { it.id == model.id } ?: return
            val file = fileFor(entry)
            if (file.exists()) file.delete()
            entry.mmprojFileName?.let { name ->
                val projector = File(dir, name)
                if (projector.exists()) projector.delete()
            }
            val updated = current.filterNot { it.id == entry.id }
            writeRegistry(updated)
            cache = updated
        }
    }

    /** Best-effort detection of which engine a picked file belongs to. */
    fun detectFormat(uri: Uri): ModelFormat {
        val name = queryDisplayName(uri)?.lowercase(Locale.US).orEmpty()
        if (name.endsWith(ModelFormat.Gguf.extension)) return ModelFormat.Gguf
        if (name.endsWith(ModelFormat.LiteRtLm.extension)) return ModelFormat.LiteRtLm
        return if (readHeader(uri).startsWithGgufMagic()) ModelFormat.Gguf else ModelFormat.LiteRtLm
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    private fun cleanDisplayName(raw: String?, format: ModelFormat): String {
        val cleaned = raw?.substringAfterLast('/')?.substringAfterLast('\\')?.trim().orEmpty()
        return cleaned.ifBlank { "model${format.extension}" }.take(160)
    }

    private fun readHeader(uri: Uri): ByteArray = runCatching {
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            val header = ByteArray(4)
            var read = 0
            while (read < 4) {
                val n = input.read(header, read, 4 - read)
                if (n < 0) break
                read += n
            }
            header.copyOf(read)
        } ?: ByteArray(0)
    }.getOrDefault(ByteArray(0))

    private fun ByteArray.startsWithGgufMagic(): Boolean =
        size >= 4 && this[0] == 'G'.code.toByte() && this[1] == 'G'.code.toByte() &&
            this[2] == 'U'.code.toByte() && this[3] == 'F'.code.toByte()

    /**
     * Copies [uri] into app storage and adds it to the model library. Adding a
     * file with the same display name and format replaces that earlier entry
     * (keeping its id so an active selection survives).
     */
    suspend fun importFrom(
        uri: Uri,
        format: ModelFormat,
        preferredName: String? = null,
        onProgress: (Float) -> Unit,
    ): StoredModel = withContext(Dispatchers.IO) {
        val header = readHeader(uri)
        val isGgufFile = header.startsWithGgufMagic()
        if (format == ModelFormat.Gguf && !isGgufFile) {
            error("This file is not a GGUF model (missing GGUF header)")
        }
        if (format == ModelFormat.LiteRtLm && isGgufFile) {
            error("This is a GGUF model — choose the GGUF engine to import it")
        }

        val name = cleanDisplayName(preferredName ?: queryDisplayName(uri), format)
        val resolver = appContext.contentResolver
        val total = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        val tmp = File(dir, "import-${System.nanoTime()}.part")
        try {
            var copied = 0L
            resolver.openInputStream(uri)!!.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20) // 1 MB chunks
                    var lastPct = -1
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        copied += n
                        if (total > 0) {
                            val pct = (copied * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onProgress(pct / 100f) }
                        }
                    }
                }
            }
            coroutineContext.ensureActive()
            check(copied > 0) { "Selected file is empty" }
            val size = tmp.length()
            return@withContext synchronized(lock) {
                val current = loadLocked()
                val existing = current.firstOrNull {
                    it.format == format && it.name.equals(name, ignoreCase = true)
                }
                val id = existing?.id ?: nextIdLocked(current)
                val fileName = existing?.fileName ?: "$id${format.extension}"
                val target = File(dir, fileName)
                if (target.exists()) check(target.delete()) { "Could not replace model file" }
                check(tmp.renameTo(target)) { "Could not save model file" }
                val entry = StoredModel(
                    id = id,
                    name = name,
                    format = format,
                    fileName = fileName,
                    sizeBytes = size,
                    addedAt = System.currentTimeMillis(),
                )
                val updated = (current.filterNot { it.id == id } + entry).sortedByDescending { it.addedAt }
                writeRegistry(updated)
                cache = updated
                entry
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * Attaches a multimodal projector (mmproj) to a GGUF model. This is what
     * enables image input for llama.cpp; the projector must come from the same
     * repository as the model.
     */
    suspend fun attachMmproj(modelId: String, uri: Uri): StoredModel = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val current = loadLocked()
            val entry = current.firstOrNull { it.id == modelId } ?: error("Model not found")
            val target = File(dir, "${entry.id}.mmproj")
            val tmp = File(dir, "mmproj-${System.nanoTime()}.part")
            try {
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: error("Could not open the projector file")
                input.use { source ->
                    tmp.outputStream().use { out -> source.copyTo(out, 1 shl 20) }
                }
                check(tmp.length() > 0L) { "The projector file is empty" }
                if (target.exists()) check(target.delete()) { "Could not replace the projector" }
                check(tmp.renameTo(target)) { "Could not save the projector" }
                val updated = entry.copy(mmprojFileName = target.name)
                val list = current.map { if (it.id == entry.id) updated else it }
                writeRegistry(list)
                cache = list
                updated
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    /** Removes the projector from a model (image input is disabled again). */
    suspend fun detachMmproj(modelId: String): StoredModel = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val current = loadLocked()
            val entry = current.firstOrNull { it.id == modelId } ?: error("Model not found")
            entry.mmprojFileName?.let { name ->
                val file = File(dir, name)
                if (file.exists()) file.delete()
            }
            val updated = entry.copy(mmprojFileName = null)
            val list = current.map { if (it.id == entry.id) updated else it }
            writeRegistry(list)
            cache = list
            updated
        }
    }

    companion object {
        private const val PREFS_NAME = "agent_models"
        private const val KEY_MODELS = "models"

        fun humanSize(bytes: Long): String {
            if (bytes <= 0L) return "No model installed"
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024) "%.2f GB".format(mb / 1024.0) else "%.0f MB".format(mb)
        }
    }
}
