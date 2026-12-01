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
import android.util.Log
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
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One search-result tap, start to finish:
 *
 *   1. bring the yt-dlp engine up (and refresh it if it has gone stale)
 *   2. extract + transcode the best audio to mp3 inside a private cache dir
 *   3. copy the result into public Music/ListEn through MediaStore
 *   4. keep the notification in sync with real progress the whole way
 *
 * The input is the `StreamInfoItem.url()` value from the search result — a watch
 * page. Extraction happens here rather than at tap time so a retry re-extracts
 * and gets fresh CDN URLs instead of replaying expired ones.
 *
 * Write strategy:
 *   API 29+   insert a pending MediaStore row, stream into it, flip IS_PENDING.
 *   API 26-28 write to the public Music dir, then notify the media scanner.
 */
class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val workDir: File by lazy {
        File(applicationContext.cacheDir, "listen-download/$id")
    }

    override suspend fun doWork(): Result {
        val pageUrl = inputData.getString(KEY_URL)?.trim().orEmpty()
        if (!pageUrl.startsWith("http://") && !pageUrl.startsWith("https://")) {
            return Result.failure(workDataOf(KEY_ERROR to "No track URL was passed in."))
        }

        val requestedTitle = inputData.getString(KEY_TITLE)?.trim()
            ?.takeIf { it.isNotBlank() } ?: "Audio"
        val requestedArtist = inputData.getString(KEY_ARTIST)?.trim().orEmpty()

        return try {
            // startForeground() inside the first 10 s, before any unpacking.
            setForeground(foregroundInfo(percent = 0, title = requestedTitle))
            // First run pulls a current extractor. The binary in the AAR is
            // frozen at library-release time and YouTube outruns it; extracting
            // with a stale one hangs on the player API and then fails.
            withContext(Dispatchers.IO) {
                DownloadEngine.ensureFresh(applicationContext, afterFailure = runAttemptCount > 0)
            }
            extract(pageUrl, requestedTitle, requestedArtist)
        } catch (cancel: CancellationException) {
            workDir.deleteRecursively()
            throw cancel
        } catch (t: Throwable) {
            workDir.deleteRecursively()
            Result.failure(
                workDataOf(KEY_ERROR to (t.message ?: t.javaClass.simpleName))
            )
        }
    }

    // ---------------------------------------------------------------- extraction

    private suspend fun extract(
        pageUrl: String,
        requestedTitle: String,
        requestedArtist: String
    ): Result {
        workDir.deleteRecursively()
        workDir.mkdirs()
        if (!workDir.isDirectory) {
            return Result.failure(workDataOf(KEY_ERROR to "Cache directory unavailable."))
        }

        // Progress pump: yt-dlp calls back from its own thread, the notification
        // API must be called from a coroutine. StateFlow conflates, so a burst of
        // callbacks cannot queue up foreground-service updates.
        val progress = MutableStateFlow(0)
        var lastPosted = -1

        val response = coroutineScope {
            val pump = launch {
                progress.collect { pct ->
                    if (pct == lastPosted) return@collect
                    lastPosted = pct
                    setProgressAsync(workDataOf(KEY_PROGRESS to pct))
                    setForeground(foregroundInfo(pct, requestedTitle))
                }
            }

            try {
                withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().execute(buildRequest(pageUrl), null, false) { pct, _, _ ->
                        progress.value = (pct.coerceIn(0f, 1f) * 100f).toInt()
                    }
                }
            } finally {
                pump.cancel()
            }
        }

        val produced = findProducedAudio()
        if (produced == null) {
            val detail = response.err.lineSequence()
                .map(String::trim)
                .lastOrNull { it.startsWith("ERROR") }
                ?.removePrefix("ERROR:")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: response.err.lineSequence().lastOrNull { it.isNotBlank() }?.trim()
                ?: "The extractor returned no audio."

            Log.w(
                TAG,
                "extraction failed (attempt $runAttemptCount, exit ${response.exitCode}): $detail\n" +
                    response.err.takeLast(2000)
            )

            // A retry re-runs doWork, which hits ensureFresh(afterFailure = true)
            // and pulls a current extractor before trying again — so the second
            // attempt is not the same failure repeated.
            return if (runAttemptCount < MAX_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_ERROR to detail.take(300)))
            }
        }

        progress.value = 100
        setForeground(foregroundInfo(percent = 100, title = requestedTitle))

        // The extractor's filename is already sanitised; keep it for the library.
        val title = produced.nameWithoutExtension.takeIf { it.isNotBlank() } ?: requestedTitle
        val mimeType = AudioFormats.mimeFor(produced.extension)

        val published = withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                publishScoped(produced, title, requestedArtist, mimeType)
            } else {
                publishLegacy(produced, title, requestedArtist)
            }
        }

        workDir.deleteRecursively()

        return if (published != null) {
            Result.success(
                workDataOf(
                    KEY_URI to published.uri.toString(),
                    KEY_PATH to published.displayPath,
                    KEY_TITLE to title
                )
            )
        } else {
            Result.failure(workDataOf(KEY_ERROR to "Could not write to the Music library."))
        }
    }

    private fun buildRequest(pageUrl: String) = YoutubeDLRequest(pageUrl).apply {
        // m4a first: YouTube already serves AAC in an mp4 container, so this is a
        // straight byte copy. `bestaudio` is the fallback for sources that only
        // offer webm/opus, which ExoPlayer still plays.
        addOption("-f", "bestaudio[ext=m4a]/bestaudio")
        // No -x, no --audio-format, no --embed-metadata.
        //
        // All three are ffmpeg postprocessing. When the ffmpeg unpack fails on
        // device the file downloads fine and then the postprocessor kills the
        // job, which is indistinguishable from a network failure in the UI. A
        // raw m4a needs nothing to be a valid track.
        //
        // Four parallel fragment fetches: the difference between a track taking
        // 4 seconds and taking 20 on a fragmented stream.
        addOption("--concurrent-fragments", 4)
        // A pasted playlist would otherwise yield hundreds of files.
        addOption("--no-playlist")
        // Absolute output path: yt-dlp has no working-directory argument here.
        addOption("-o", "${workDir.absolutePath}/%(title).150B.%(ext)s")
        addOption("--no-warnings")
        addOption("--newline")
        addOption("--no-mtime")
        // Fail in seconds on a dead CDN instead of sitting on a stalled socket.
        // Twenty silent seconds reads as a hang, and the user cannot tell it
        // apart from a crash.
        addOption("--socket-timeout", 12)
        addOption("--retries", 2)
        addOption("--extractor-retries", 2)
    }

    private fun findProducedAudio(): File? = workDir.listFiles()
        ?.asSequence()
        ?.filter { it.isFile && it.length() > 0L }
        ?.filter { it.extension.lowercase() in AudioFormats.EXTENSIONS }
        // The largest file is the audio; thumbnails and part files are smaller.
        ?.maxByOrNull { it.length() }

    // -------------------------------------------------------------- media store

    private data class Published(val uri: Uri, val displayPath: String)

    /** API 29+: insert a pending row, stream bytes in, then flip IS_PENDING. */
    private fun publishScoped(
        source: File,
        title: String,
        artist: String,
        mimeType: String
    ): Published? {
        val resolver = applicationContext.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(
            MediaStore.VOLUME_EXTERNAL_PRIMARY
        )

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, source.name)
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

        val uri = resolver.insert(collection, values) ?: return null

        val written = runCatching {
            resolver.openOutputStream(uri, "w")?.use { out ->
                source.inputStream().use { input -> input.copyTo(out, COPY_BUFFER) }
            } ?: error("openOutputStream returned null")
        }

        if (written.isFailure) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }

        val publish = ContentValues().apply {
            put(MediaStore.Audio.Media.IS_PENDING, 0)
        }
        resolver.update(uri, publish, null, null)

        return Published(uri, "$SUBFOLDER/${source.name}")
    }

    /** API 26-28: no scoped storage, write the file and tell the scanner. */
    private fun publishLegacy(source: File, title: String, artist: String): Published? {
        val granted = ContextCompat.checkSelfPermission(
            applicationContext, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) return null

        @Suppress("DEPRECATION")
        val musicDir = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_MUSIC
        )
        val target = File(musicDir, SUBFOLDER).apply { mkdirs() }
        val dest = File(target, source.name)

        return runCatching {
            source.inputStream().use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output, COPY_BUFFER)
                }
            }
            MediaScannerConnection.scanFile(
                applicationContext, arrayOf(dest.absolutePath), null, null
            )
            Published(Uri.fromFile(dest), "$SUBFOLDER/${dest.name}")
        }.getOrNull()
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
                    percent <= 0 -> "Preparing the extractor…"
                    percent >= 100 -> "Saving to Music…"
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

    companion object {
        const val TAG_ALL = "listen-download"
        private const val TAG = "ListEnDownload"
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

        /** Attempt 0 plus one retry, which re-extracts with fresh URLs. */
        private const val MAX_ATTEMPTS = 1
    }
}
