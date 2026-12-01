package com.killywilly.listen.download

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.killywilly.listen.ListEnApp
import com.killywilly.listen.MainActivity
import com.killywilly.listen.R
import com.killywilly.listen.data.AudioFormats
import com.killywilly.listen.search.ResolvedAudio
import com.killywilly.listen.search.SearchRepository
import com.killywilly.listen.search.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * One search-result tap, start to finish:
 *
 *   1. resolve the watch-page URL into a direct CDN audio URL (NewPipe)
 *   2. stream those bytes into the public Music/ListEn directory
 *   3. keep the notification in sync with real byte progress the whole way
 *
 * The worker takes the `StreamInfoItem.url()` value from the search result, not
 * a pre-resolved CDN link. Resolution happens inside the worker on purpose: CDN
 * URLs expire, so a retry has to mint a fresh one rather than replay a dead one.
 *
 * Write strategy:
 *   API 29+   insert a pending MediaStore row, stream into it, flip IS_PENDING.
 *   API 26-28 write to the public Music dir, then notify the media scanner.
 *
 * A failed or cancelled transfer deletes its own row, so the library never
 * grows a zero-byte ghost.
 */
class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val pageUrl = inputData.getString(KEY_URL)?.trim().orEmpty()
        if (!pageUrl.startsWith("http://") && !pageUrl.startsWith("https://")) {
            return Result.failure(workDataOf(KEY_ERROR to "No track URL was passed in."))
        }

        val requestedTitle = inputData.getString(KEY_TITLE)?.trim()
            ?.takeIf { it.isNotBlank() } ?: "Audio"
        val requestedArtist = inputData.getString(KEY_ARTIST)?.trim().orEmpty()

        return try {
            // startForeground() inside the first 10 s, before the network work.
            setForeground(foregroundInfo(percent = 0, title = requestedTitle))

            val resolved = withContext(Dispatchers.IO) {
                SearchRepository(applicationContext).resolveAudioStream(pageUrl)
            }

            resolved.fold(
                onSuccess = { audio ->
                    val title = audio.title.takeIf { it.isNotBlank() } ?: requestedTitle
                    val artist = requestedArtist.ifBlank { audio.artist }
                    withContext(Dispatchers.IO) { transfer(audio, title, artist) }
                },
                onFailure = { failure ->
                    if (runAttemptCount < MAX_RESOLVE_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure(
                            workDataOf(KEY_ERROR to "Could not reach the audio: ${failure.toUserMessage()}")
                        )
                    }
                }
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Result.failure(
                workDataOf(KEY_ERROR to (t.message ?: t.javaClass.simpleName))
            )
        }
    }

    // ------------------------------------------------------------------ transfer

    private suspend fun transfer(audio: ResolvedAudio, title: String, artist: String): Result {
        val request = Request.Builder()
            .url(audio.url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                return if (response.code in RETRYABLE_CODES &&
                    runAttemptCount < MAX_RESOLVE_ATTEMPTS
                ) {
                    // An expired token looks like a 403/410. Retry re-resolves.
                    Result.retry()
                } else {
                    Result.failure(
                        workDataOf(KEY_ERROR to "Server returned HTTP ${response.code}.")
                    )
                }
            }

            val body = response.body
                ?: return Result.failure(workDataOf(KEY_ERROR to "Empty response body."))

            val totalBytes = body.contentLength()
            val contentType = response.header("Content-Type")
            val extension = contentType
                ?.takeIf { it.startsWith("audio/") }
                ?.let(AudioFormats::extensionFor)
                ?: audio.extension
            val mimeType = AudioFormats.mimeFor(extension)
            val displayName = safeFileName(title, extension)

            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                transferScoped(body, displayName, mimeType, title, artist, totalBytes)
            } else {
                transferLegacy(body, displayName, mimeType, title, totalBytes)
            }
        }
    }

    private suspend fun transferScoped(
        body: okhttp3.ResponseBody,
        displayName: String,
        mimeType: String,
        title: String,
        artist: String,
        totalBytes: Long
    ): Result {
        val resolver = applicationContext.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(
            MediaStore.VOLUME_EXTERNAL_PRIMARY
        )

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.TITLE, title)
            put(MediaStore.Audio.Media.ARTIST, artist.ifBlank { null })
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
            put(
                MediaStore.Audio.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MUSIC}/$SUBFOLDER"
            )
        }

        val uri = resolver.insert(collection, values)
            ?: return Result.failure(
                workDataOf(KEY_ERROR to "Could not create the MediaStore row.")
            )

        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                body.byteStream().use { input ->
                    copyWithProgress(input, output, totalBytes, title)
                }
            } ?: error("openOutputStream returned null")

            val publish = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            resolver.update(uri, publish, null, null)

            return Result.success(
                workDataOf(
                    KEY_URI to uri.toString(),
                    KEY_PATH to "$SUBFOLDER/$displayName",
                    KEY_TITLE to title
                )
            )
        } catch (cancel: CancellationException) {
            runCatching { resolver.delete(uri, null, null) }
            throw cancel
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            return Result.failure(workDataOf(KEY_ERROR to (t.message ?: "Write failed.")))
        }
    }

    private suspend fun transferLegacy(
        body: okhttp3.ResponseBody,
        displayName: String,
        mimeType: String,
        title: String,
        totalBytes: Long
    ): Result {
        val granted = ContextCompat.checkSelfPermission(
            applicationContext, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return Result.failure(
                workDataOf(KEY_ERROR to "Storage permission is required on Android 8 and 9.")
            )
        }
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            return Result.failure(workDataOf(KEY_ERROR to "External storage is not mounted."))
        }

        @Suppress("DEPRECATION")
        val musicDir = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_MUSIC
        )
        val target = File(musicDir, SUBFOLDER).apply { mkdirs() }
        val dest = File(target, displayName)

        return try {
            dest.outputStream().use { output ->
                body.byteStream().use { input ->
                    copyWithProgress(input, output, totalBytes, title)
                }
            }
            MediaScannerConnection.scanFile(
                applicationContext, arrayOf(dest.absolutePath), arrayOf(mimeType), null
            )
            Result.success(
                workDataOf(
                    KEY_URI to Uri.fromFile(dest).toString(),
                    KEY_PATH to "$SUBFOLDER/$displayName",
                    KEY_TITLE to title
                )
            )
        } catch (cancel: CancellationException) {
            dest.delete()
            throw cancel
        } catch (t: Throwable) {
            dest.delete()
            Result.failure(workDataOf(KEY_ERROR to (t.message ?: "Write failed.")))
        }
    }

    /**
     * 64 KB chunks, notification throttled to whole-percent changes. Without the
     * gate a fast CDN fires hundreds of foreground updates per second and the
     * system starts dropping them.
     */
    private suspend fun copyWithProgress(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        totalBytes: Long,
        title: String
    ) {
        val buffer = ByteArray(COPY_BUFFER)
        var written = 0L
        var lastPercent = -1

        while (true) {
            if (isStopped) throw CancellationException("Worker cancelled")

            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue

            output.write(buffer, 0, read)
            written += read

            if (totalBytes > 0L) {
                val percent = ((written * 100L) / totalBytes).toInt().coerceIn(0, 99)
                if (percent != lastPercent) {
                    lastPercent = percent
                    setProgressAsync(workDataOf(KEY_PROGRESS to percent))
                    setForeground(foregroundInfo(percent, title))
                }
            }
        }

        output.flush()
    }

    // ------------------------------------------------------------- notification

    private fun foregroundInfo(percent: Int, title: String): ForegroundInfo {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        return ForegroundInfo(NOTIFICATION_ID, buildNotification(percent, title), type)
    }

    private fun buildNotification(percent: Int, title: String): Notification {
        val openApp = PendingIntent.getActivity(
            applicationContext,
            REQUEST_OPEN,
            Intent(applicationContext, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_DOWNLOAD)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancel = PendingIntent.getBroadcast(
            applicationContext,
            REQUEST_CANCEL,
            Intent(applicationContext, DownloadCancelReceiver::class.java).apply {
                action = DownloadCancelReceiver.ACTION_CANCEL
                putExtra(DownloadCancelReceiver.EXTRA_WORK_ID, id.toString())
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(applicationContext, ListEnApp.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(
                when {
                    percent <= 0 -> "Resolving the stream…"
                    percent >= 99 -> "Finishing…"
                    else -> "$percent%"
                }
            )
            .setProgress(100, percent.coerceIn(0, 100), percent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp)
            .addAction(0, "Cancel", cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun safeFileName(title: String, extension: String): String {
        val cleaned = title
            .replace(ILLEGAL_FILE_CHARS, " ")
            .replace(WHITESPACE_RUN, " ")
            .trim()
            .trim('.')
            .take(MAX_NAME_LENGTH)
            .ifBlank { "Audio" }
        return "$cleaned.$extension"
    }

    companion object {
        const val TAG_ALL = "listen-download"
        const val KEY_URL = "url"
        const val KEY_TITLE = "title"
        const val KEY_ARTIST = "artist"
        const val KEY_PROGRESS = "progress"
        const val KEY_ERROR = "error"
        const val KEY_URI = "uri"
        const val KEY_PATH = "path"

        private const val SUBFOLDER = "ListEn"
        private const val NOTIFICATION_ID = 0x1A5E
        private const val REQUEST_OPEN = 100
        private const val REQUEST_CANCEL = 101
        private const val COPY_BUFFER = 64 * 1024
        private const val MAX_NAME_LENGTH = 120

        /** Resolve attempt 0 plus 2 retries; each retry mints a fresh CDN URL. */
        private const val MAX_RESOLVE_ATTEMPTS = 2

        private val RETRYABLE_CODES = setOf(403, 408, 410, 429, 500, 502, 503, 504)

        // YouTube's CDN rejects requests without a plausible UA on some routes.
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        private val ILLEGAL_FILE_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
        private val WHITESPACE_RUN = Regex("""\s+""")

        /** One client for the whole process; the worker can run more than once. */
        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.MINUTES)
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .build()
        }
    }
}
