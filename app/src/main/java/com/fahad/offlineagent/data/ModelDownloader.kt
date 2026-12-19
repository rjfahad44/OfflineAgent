package com.fahad.offlineagent.data

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downloads a model file with the system DownloadManager (so progress survives
 * Doze and the file lands outside private storage), then hands the file to
 * [ModelStore] which copies it into app-private storage.
 *
 * The transfer itself is done by the platform, which is why the app needs the
 * INTERNET permission only for this screen; inference never touches the network.
 */
class ModelDownloader(
    private val context: Context,
    private val store: ModelStore,
) {

    suspend fun download(url: String, format: ModelFormat, onProgress: (Float) -> Unit): StoredModel =
        withContext(Dispatchers.IO) {
        val parsed = Uri.parse(url.trim())
        require(parsed.scheme == "https" || parsed.scheme == "http") {
            "Enter a direct http(s) link to a ${format.extension} file"
        }

        val segment = parsed.lastPathSegment?.substringAfterLast('/')
        val name = if (!segment.isNullOrBlank() && segment.contains('.')) segment else "model${format.extension}"
        val target = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
            "download-$name",
        )
        if (target.exists()) target.delete()

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(parsed)
            .setTitle(name)
            .setDescription("Offline Agent model")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(target))
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)

        val id = dm.enqueue(request)

        try {
            while (true) {
                delay(600)
                val cursor = dm.query(DownloadManager.Query().setFilterById(id))
                    ?: error("Download cancelled")
                cursor.use { c ->
                    if (!c.moveToFirst()) error("Download cancelled")
                    val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 0.98f))

                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            onProgress(0.99f)
                            return@withContext store.importFrom(
                                uri = Uri.fromFile(target),
                                format = format,
                                preferredName = name,
                                onProgress = onProgress,
                            )
                        }

                        DownloadManager.STATUS_FAILED -> {
                            val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                            error("Download failed (reason $reason)")
                        }
                    }
                }
            }
            error("Download cancelled")
        } catch (e: kotlinx.coroutines.CancellationException) {
            // The polling loop owns the UI progress; also stop the system transfer.
            runCatching { dm.remove(id) }
            throw e
        } finally {
            // Keep app storage clean whether we succeeded, failed or cancelled.
            if (target.exists()) target.delete()
        }
    }
}
