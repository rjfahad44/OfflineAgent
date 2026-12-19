package com.fahad.offlineagent.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Keeps one model per engine in app-private storage:
 *  - model.litertlm for LiteRT-LM
 *  - model.gguf for llama.cpp
 * Both may be installed at once. The user picks a file once (from Downloads,
 * SD card, etc.), no network needed.
 */
class ModelStore(private val context: Context) {
    private val dir get() = File(context.filesDir, "models").apply { mkdirs() }

    fun fileFor(format: ModelFormat): File = File(dir, format.fileName)

    private fun partFile(format: ModelFormat): File = File(dir, "${format.fileName}.part")

    fun isInstalled(format: ModelFormat): Boolean =
        fileFor(format).let { it.exists() && it.length() > 0 }

    fun modelSizeBytes(format: ModelFormat): Long =
        if (isInstalled(format)) fileFor(format).length() else 0L

    fun humanSize(format: ModelFormat): String {
        val bytes = modelSizeBytes(format)
        if (bytes <= 0) return "No model installed"
        val mb = bytes / (1024.0 * 1024.0)
        val size = if (mb >= 1024) "%.2f GB".format(mb / 1024.0) else "%.0f MB".format(mb)
        return "$size · ${fileFor(format).name}"
    }

    /** Removes the installed model of [format] (and any partial copy). */
    fun delete(format: ModelFormat) {
        val f = fileFor(format)
        if (f.exists()) f.delete()
        val p = partFile(format)
        if (p.exists()) p.delete()
    }

    /** Best-effort detection of which engine a picked file belongs to. */
    fun detectFormat(uri: Uri): ModelFormat {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()?.lowercase().orEmpty()
        if (name.endsWith(ModelFormat.Gguf.extension)) return ModelFormat.Gguf
        if (name.endsWith(ModelFormat.LiteRtLm.extension)) return ModelFormat.LiteRtLm
        return if (readHeader(uri).startsWithGgufMagic()) ModelFormat.Gguf else ModelFormat.LiteRtLm
    }

    private fun readHeader(uri: Uri): ByteArray = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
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

    suspend fun importFrom(uri: Uri, format: ModelFormat, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val header = readHeader(uri)
        val isGgufFile = header.startsWithGgufMagic()
        if (format == ModelFormat.Gguf && !isGgufFile) {
            error("This file is not a GGUF model (missing GGUF header)")
        }
        if (format == ModelFormat.LiteRtLm && isGgufFile) {
            error("This is a GGUF model — choose the GGUF engine to import it")
        }

        val resolver = context.contentResolver
        val total = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        val tmp = partFile(format)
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
            check(copied > 0) { "Selected file is empty" }
            check(tmp.renameTo(fileFor(format))) { "Could not save model file" }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
