package com.killywilly.listen.download

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the bundled yt-dlp + ffmpeg install.
 *
 * `init()` unpacks ~40 MB of python and the yt-dlp binary into the app's no-backup
 * files dir, so it runs exactly once per process, off the main thread, behind a
 * lock — two workers can land here at the same time.
 *
 * [refresh] is separate on purpose: pulling a fresh yt-dlp build is a network
 * download, so search never pays that cost. The worker does.
 */
object DownloadEngine {

    /** yt-dlp rots as sites change; check for a new build every few days. */
    private const val UPDATE_INTERVAL_MS = 3L * 24 * 60 * 60 * 1000
    private const val PREFS = "listen_engine"
    private const val KEY_LAST_UPDATE = "last_update"

    private val ready = AtomicBoolean(false)
    private val mutex = Mutex()

    suspend fun ensure(context: Context) = withContext(Dispatchers.IO) {
        if (ready.get()) return@withContext
        mutex.withLock {
            if (ready.get()) return@withLock
            val app = context.applicationContext
            YoutubeDL.getInstance().init(app)
            // ffmpeg is optional at runtime: without it we still get a raw m4a.
            runCatching { FFmpeg.getInstance().init(app) }
            ready.set(true)
        }
    }

    /**
     * Best-effort extractor update. Runs at most once every [UPDATE_INTERVAL_MS],
     * and a failed update is not an error — the bundled build still works.
     */
    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_UPDATE, 0L)
        if (System.currentTimeMillis() - last < UPDATE_INTERVAL_MS) return@withContext

        runCatching { YoutubeDL.getInstance().updateYoutubeDL(app) }
        prefs.edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
    }
}
