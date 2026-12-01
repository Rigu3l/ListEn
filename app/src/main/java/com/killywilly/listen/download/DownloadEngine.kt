package com.killywilly.listen.download

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the bundled yt-dlp + ffmpeg install.
 *
 * `init()` unpacks ~40 MB of python and the yt-dlp binary into the app's no-backup
 * files dir. That unpack is the single slowest thing the app does, and it happens
 * once per install — so it is warmed from [warm] the moment the process starts,
 * not left to stall the first search.
 *
 * `refresh()` is separate on purpose: pulling a fresh yt-dlp build is a network
 * download and belongs on the failure path, never on the happy path.
 */
object DownloadEngine {

    /** yt-dlp rots as sites change; only check when extraction actually fails. */
    private const val UPDATE_INTERVAL_MS = 6L * 60 * 60 * 1000
    private const val PREFS = "listen_engine"
    private const val KEY_LAST_UPDATE = "last_update"

    private val ready = AtomicBoolean(false)
    private val warmStarted = AtomicBoolean(false)
    private val mutex = Mutex()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isReady(): Boolean = ready.get()

    /**
     * Fire-and-forget warm-up. Called from Application.onCreate so the unpack
     * overlaps with the user reading the first screen instead of blocking it.
     */
    fun warm(context: Context) {
        if (ready.get() || !warmStarted.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch { runCatching { ensure(app) } }
    }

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
     * Best-effort extractor update, gated to once every [UPDATE_INTERVAL_MS].
     * Only called after an extraction failure — a successful run never pays for
     * this, and a failed update is not an error: the bundled build still works.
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
