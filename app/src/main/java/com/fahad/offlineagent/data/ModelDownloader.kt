package com.fahad.offlineagent.data

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Downloads a model file with the system DownloadManager (so progress survives
 * Doze and the file lands outside private storage), then hands the file to
 * [ModelStore] which validates and copies it into app-private storage.
 *
 * The transfer itself is done by the platform, which is why the app needs the
 * INTERNET permission only for this screen; inference never touches the network.
 */
class ModelDownloader(
    private val context: Context,
    private val store: ModelStore,
) {

    suspend fun download(
        url: String,
        format: ModelFormat,
        preferredName: String? = null,
        onProgress: (Float) -> Unit,
    ): StoredModel = withContext(Dispatchers.IO) {
        val parsed = Uri.parse(url.trim())
        require(parsed.scheme == "https" || parsed.scheme == "http") {
            "Enter a direct http(s) link to a ${format.extension} file"
        }

        val segment = parsed.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
        val urlName = segment.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        }
        // Friendly mismatch check: a .gguf link should not be saved as LiteRT-LM.
        val lowerUrlName = urlName?.lowercase(Locale.ROOT).orEmpty()
        if (lowerUrlName.endsWith(".gguf") && format != ModelFormat.Gguf) {
            error("This link points to a .gguf file — choose the GGUF engine to download it.")
        }
        if (lowerUrlName.endsWith(".litertlm") && format != ModelFormat.LiteRtLm) {
            error("This link points to a .litertlm file — choose the LiteRT-LM engine to download it.")
        }

        val cleanPreferred = preferredName?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.takeIf { it.isNotBlank() }
        val rawName = cleanPreferred
            ?: urlName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "model${format.extension}"
        val name = if (rawName.contains('.')) rawName else rawName + format.extension
        val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(140)
        val downloadDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val target = File(downloadDir, "dl-${System.nanoTime()}-$safeName")
        if (target.exists()) target.delete()

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(parsed)
            .setTitle(safeName)
            .setDescription("Offline Agent model")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(target))
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)

        val id = try {
            dm.enqueue(request)
        } catch (t: Throwable) {
            if (target.exists()) target.delete()
            error("Could not start the download: ${t.message ?: "unknown error"}")
        }

        var completed = false
        try {
            while (true) {
                delay(500)
                val query = dm.query(DownloadManager.Query().setFilterById(id))
                    ?: error("Download was cancelled")
                query.use { c ->
                    if (!c.moveToFirst()) error("Download was cancelled")
                    val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 0.98f))

                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            onProgress(0.99f)
                            val imported = store.importFrom(
                                uri = Uri.fromFile(target),
                                format = format,
                                preferredName = safeName,
                                onProgress = onProgress,
                            )
                            completed = true
                            return@withContext imported
                        }

                        DownloadManager.STATUS_FAILED -> {
                            val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                            error(describeFailure(reason))
                        }
                    }
                }
            }
            error("Download was cancelled")
        } catch (e: CancellationException) {
            // The polling loop owns the UI progress; also stop the system transfer.
            runCatching { dm.remove(id) }
            throw e
        } catch (t: Throwable) {
            // A failed / rejected import should not leave the transfer behind.
            if (!completed) runCatching { dm.remove(id) }
            throw t
        } finally {
            // The model was copied into app-private storage by importFrom; the
            // temporary download target is no longer needed either way.
            runCatching { if (target.exists()) target.delete() }
        }
    }

    private fun describeFailure(reason: Int): String = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE ->
            "Not enough free storage for this model. Free some space and try again."
        DownloadManager.ERROR_DEVICE_NOT_FOUND ->
            "Storage is not available right now."
        DownloadManager.ERROR_HTTP_DATA_ERROR,
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE ->
            "The download failed. Check the link and your connection, then try again."
        DownloadManager.ERROR_CANNOT_RESUME ->
            "The download could not be resumed. Check your connection and try again."
        else -> "Download failed (reason $reason)"
    }
}
