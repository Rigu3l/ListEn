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
 * Two separate costs, and they must not be confused:
 *
 *  - [ensure] unpacks the bundled python + binary (~40 MB) into no-backup
 *    storage. Local only, once per process. Search pays this and nothing more.
 *
 *  - [ensureFresh] additionally pulls a current yt-dlp build. The binary baked
 *    into the AAR is frozen at library-release time; YouTube changes faster than
 *    that, and a stale extractor hangs on the player API and then dies. That is
 *    a download-path-only cost — a search does not need a current extractor to
 *    list titles.
 *
 * The update is stamped in prefs, so it runs once per install and then again
 * only after a failure, never on the happy path.
 */
object DownloadEngine {

    /** Only refreshed after a failed extraction, and never more often than this. */
    private const val RETRY_INTERVAL_MS = 60L * 60 * 1000
    private const val PREFS = "listen_engine"
    private const val KEY_VERSION = "ytdlp_version"
    private const val KEY_LAST_ATTEMPT = "last_update_attempt"

    private val ready = AtomicBoolean(false)
    private val warmStarted = AtomicBoolean(false)
    private val mutex = Mutex()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isReady(): Boolean = ready.get()

    /** yt-dlp's own version string, or null before [ensure] has run. */
    fun version(context: Context): String? =
        runCatching { YoutubeDL.version(context.applicationContext) }.getOrNull()

    /**
     * Fire-and-forget warm-up. Called from Application.onCreate so the unpack
     * overlaps with the user reading the first screen instead of blocking it.
     */
    fun warm(context: Context) {
        if (ready.get() || !warmStarted.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch { runCatching { ensure(app) } }
    }

    /** Unpack + init. No network. Safe to call from anywhere, any number of times. */
    suspend fun ensure(context: Context) = withContext(Dispatchers.IO) {
        if (ready.get()) return@withContext
        mutex.withLock {
            if (ready.get()) return@withLock
            val app = context.applicationContext
            YoutubeDL.getInstance().init(app)
            // ffmpeg is not on the download path any more, but the library still
            // bundles it and other formats need it. A failure here is not fatal.
            runCatching { FFmpeg.getInstance().init(app) }
            ready.set(true)
        }
    }

    /**
     * [ensure] plus a current extractor. Call this before extraction, never
     * before search.
     *
     * @param afterFailure true when the caller just watched an extraction fail.
     *   That is the only case allowed to re-check inside [RETRY_INTERVAL_MS].
     * @return the extractor version in use, or null if it could not be read.
     */
    suspend fun ensureFresh(context: Context, afterFailure: Boolean = false): String? {
        ensure(context)
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        val stamp = prefs.getString(KEY_VERSION, null)
        val lastAttempt = prefs.getLong(KEY_LAST_ATTEMPT, 0L)
        val elapsed = System.currentTimeMillis() - lastAttempt

        val shouldUpdate = when {
            stamp == null -> true
            !afterFailure -> false
            elapsed >= RETRY_INTERVAL_MS -> true
            else -> false
        }
        if (!shouldUpdate) return version(app)

        return withContext(Dispatchers.IO) {
            // A failed update is not an error: the bundled build still works, and
            // a network problem here should not fail the download itself.
            val updated = runCatching { YoutubeDL.getInstance().updateYoutubeDL(app) }
                .isSuccess
            val installed = version(app)

            val editor = prefs.edit().putLong(KEY_LAST_ATTEMPT, System.currentTimeMillis())
            // Only stamp success. A failed pull leaves the key null so the next
            // download tries again instead of trusting a broken state.
            if (updated && installed != null) editor.putString(KEY_VERSION, installed)
            editor.apply()

            installed
        }
    }
}
