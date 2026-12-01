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
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One download, start to finish:
 *
 *   1. initialise the bundled yt-dlp/ffmpeg engine (idempotent, once per process)
 *   2. extract + transcode to mp3 inside a private cache dir
 *   3. copy the result into public Music/ via MediaStore
 *   4. keep the notification in sync with real byte progress the whole way
 *
 * Everything that touches disk or network runs on IO. The only main-thread work
 * is the notification pump, which is driven by a conflated StateFlow so a burst
 * of progress callbacks cannot queue up foreground-service updates.
 */
class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val workDir: File by lazy {
        File(applicationContext.cacheDir, "listen-download/${id}")
    }

    override suspend fun doWork(): Result {
        val url = inputData.getString(KEY_URL)?.trim().orEmpty()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return Result.failure(workDataOf(KEY_ERROR to "That is not a link."))
        }

        return try {
            runDownload(url)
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

    private suspend fun runDownload(url: String): Result {
        setForeground(foregroundInfo(percent = 0, title = titleFor(url)))
        ensureEngine()

        workDir.mkdirs()
        if (!workDir.isDirectory) {
            return Result.failure(workDataOf(KEY_ERROR to "Cache directory unavailable."))
        }

        // Progress pump: yt-dlp calls back from its own thread, the notification
        // API must be called from a coroutine. StateFlow conflates, so a burst
        // of callbacks cannot queue up foreground-service updates.
        // CoroutineWorker is not a CoroutineScope, hence the explicit scope.
        val progress = MutableStateFlow(0)
        var lastPosted = -1

        coroutineScope {
            val pump = launch {
                progress.collect { pct ->
                    if (pct == lastPosted) return@collect
                    lastPosted = pct
                    setProgressAsync(workDataOf(KEY_PROGRESS to pct))
                    setForeground(foregroundInfo(pct, titleFor(url)))
                }
            }

            try {
                val request = buildRequest(url)
                // execute() blocks on Process.waitFor(), so keep it off Default.
                // The third positional arg (redirectErrorStream) disambiguates
                // the two execute() overloads; the trailing lambda is progress.
                withContext(Dispatchers.IO) {
                    YoutubeDL.getInstance().execute(request, null, false) { pct, _, _ ->
                        progress.value = (pct.coerceIn(0f, 1f) * 100f).toInt()
                    }
                }
            } finally {
                pump.cancel()
            }
        }

        val produced = findProducedAudio()
            ?: return Result.failure(
                workDataOf(KEY_ERROR to "No audio file came back from the extractor.")
            )

        progress.value = 100
        setForeground(foregroundInfo(percent = 100, title = titleFor(url)))

        val title = produced.nameWithoutExtension
        val mime = AudioFormats.mimeFor(produced.extension)
        val published = publishToMusic(produced, title, mime)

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

    // ---------------------------------------------------------------- extractor

    private fun buildRequest(url: String) = YoutubeDLRequest(url).apply {
        // Audio-only source. `best` is the fallback for sites without a
        // dedicated audio-only format.
        addOption("-f", "bestaudio/best")
        // Extract + transcode. ffmpeg is bundled, so mp3 always succeeds.
        addOption("-x")
        addOption("--audio-format", "mp3")
        addOption("--audio-quality", "0")
        // A pasted playlist URL should still yield one track, not 400.
        addOption("--no-playlist")
        // Absolute output path: the library no longer takes a directory argument.
        // Keep the filename sane without stripping unicode.
        addOption("-o", "${workDir.absolutePath}/%(title).150B.%(ext)s")
        // Quiet the console noise; the callback carries what we need.
        addOption("--no-warnings")
        addOption("--newline")
    }

    private fun findProducedAudio(): File? = workDir.listFiles()
        ?.asSequence()
        ?.filter { it.isFile && it.length() > 0L }
        ?.filter { it.extension.lowercase() in AudioFormats.EXTENSIONS }
        // The largest file is the audio; thumbnails/part files are smaller.
        ?.maxByOrNull { it.length() }

    private suspend fun ensureEngine() = withContext(Dispatchers.IO) {
        if (engineReady.get()) return@withContext
        engineMutex.withLock {
            if (engineReady.get()) return@withLock
            // init() unpacks python + the yt-dlp binary into the app's files dir.
            YoutubeDL.getInstance().init(applicationContext)
            // ffmpeg is optional at runtime: if it fails we still get m4a.
            runCatching { FFmpeg.getInstance().init(applicationContext) }
            engineReady.set(true)
        }
    }

    // -------------------------------------------------------------- media store

    private data class Published(val uri: Uri, val displayPath: String)

    private suspend fun publishToMusic(
        source: File,
        title: String,
        mimeType: String
    ): Published? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishScoped(source, title, mimeType)
        } else {
            publishLegacy(source, title)
        }
    }

    /** API 29+: insert a pending row, stream bytes in, then flip IS_PENDING. */
    private fun publishScoped(source: File, title: String, mimeType: String): Published? {
        val resolver = applicationContext.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(
            MediaStore.VOLUME_EXTERNAL_PRIMARY
        )

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, source.name)
            put(MediaStore.Audio.Media.TITLE, title)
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
                source.inputStream().use { input -> input.copyTo(out, DEFAULT_COPY_BUFFER) }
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
    private fun publishLegacy(source: File, title: String): Published? {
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
                    input.copyTo(output, DEFAULT_COPY_BUFFER)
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
                    percent <= 0 -> "Reading the link…"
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

    private fun titleFor(url: String): String =
        runCatching { Uri.parse(url).host }.getOrNull()?.removePrefix("www.")
            ?.let { "Audio from $it" }
            ?: "Downloading audio"

    companion object {
        const val TAG_ALL = "listen-download"
        const val KEY_URL = "url"
        const val KEY_PROGRESS = "progress"
        const val KEY_TITLE = "title"
        const val KEY_ERROR = "error"
        const val KEY_URI = "uri"
        const val KEY_PATH = "path"

        private const val SUBFOLDER = "ListEn"
        private const val NOTIFICATION_ID = 0x1A5E
        private const val REQUEST_OPEN = 100
        private const val REQUEST_CANCEL = 101
        private const val DEFAULT_COPY_BUFFER = 64 * 1024

        // yt-dlp init unpacks ~40 MB of python; do it once per process, never twice.
        private val engineReady = AtomicBoolean(false)
        private val engineMutex = Mutex()
    }
}
