package com.killywilly.listen.search

import android.content.Context
import com.killywilly.listen.download.DownloadEngine
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

/**
 * Catalogue search, backed by yt-dlp's `ytsearch` pseudo-URL.
 *
 * `ytsearch20:<query>` with `--flat-playlist --dump-json` returns one JSON object
 * per line without hitting each video page, which is what keeps a 20-row search
 * down to a single network round trip. Every field read here is flat-entry data;
 * nothing downstream needs a per-item extraction.
 *
 * The same binary that searches also downloads, so there is one engine to keep
 * current instead of two that drift apart.
 */
class SearchRepository(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Repeat searches (retry after a network hiccup, back out and back in) are
     * served from memory. Five minutes is short enough that a result list never
     * looks stale, long enough that the second tap is free.
     */
    private data class CachedPage(val at: Long, val results: List<SearchResult>)

    private val cache = java.util.concurrent.ConcurrentHashMap<String, CachedPage>()

    suspend fun search(query: String, limit: Int = DEFAULT_LIMIT): Result<List<SearchResult>> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return@withContext Result.success(emptyList())
            }

            val key = "${limit}:${trimmed.lowercase()}"
            cache[key]?.let { hit ->
                if (System.currentTimeMillis() - hit.at < CACHE_TTL_MS) {
                    return@withContext Result.success(hit.results)
                }
                cache.remove(key)
            }

            try {
                DownloadEngine.ensure(appContext)

                val request = YoutubeDLRequest("ytsearch${limit.coerceIn(1, MAX_LIMIT)}:$trimmed")
                    .addOption("--dump-json")
                    .addOption("--flat-playlist")
                    .addOption("--skip-download")
                    .addOption("--no-warnings")
                    // One dead entry must not blank the whole page.
                    .addOption("--ignore-errors")
                    // Fail fast instead of hanging on a stalled socket.
                    .addOption("--socket-timeout", 10)
                    .addOption("--retries", 1)

                val response = YoutubeDL.getInstance().execute(request, null, false)

                if (response.exitCode != 0 && response.out.isBlank()) {
                    return@withContext Result.failure(
                        SearchFailure.Extraction(IOException(response.err.takeLast(400)))
                    )
                }

                val results = parse(response.out, limit)
                if (results.isNotEmpty()) {
                    if (cache.size >= CACHE_ENTRIES) cache.clear()
                    cache[key] = CachedPage(System.currentTimeMillis(), results)
                }
                Result.success(results)
            } catch (io: IOException) {
                Result.failure(SearchFailure.Network(io))
            } catch (t: Throwable) {
                Result.failure(SearchFailure.Extraction(t))
            }
        }

    /**
     * yt-dlp emits one JSON object per line. Anything that is not a JSON object
     * (progress lines, stray warnings) is skipped rather than aborting the page.
     */
    private fun parse(raw: String, limit: Int): List<SearchResult> {
        val out = ArrayList<SearchResult>(limit)

        for (line in raw.lineSequence()) {
            if (out.size >= limit) break
            val trimmed = line.trim()
            if (!trimmed.startsWith("{")) continue

            val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: continue

            // Flat entries carry the bare video id in `id`; full entries carry a URL.
            val id = json.optString("id").takeIf { it.isNotBlank() }
                ?: json.optString("url").takeIf { it.isNotBlank() }
                ?: continue
            val pageUrl = if (id.startsWith("http")) id else "$WATCH_BASE$id"

            out += SearchResult(
                id = pageUrl,
                title = json.optString("title").takeIf { it.isNotBlank() } ?: "Untitled",
                uploader = json.optString("uploader")
                    .ifBlank { json.optString("channel") }
                    .ifBlank { json.optString("artist") },
                durationMs = (json.optDouble("duration", 0.0) * 1000.0).toLong()
                    .coerceAtLeast(0L),
                thumbnailUrl = thumbnailFor(json, id),
                url = pageUrl
            )
        }

        return out
    }

    private fun thumbnailFor(json: JSONObject, id: String): String {
        val direct = json.optString("thumbnail")
        if (direct.isNotBlank()) return direct

        val list = json.optJSONArray("thumbnails")
        if (list != null && list.length() > 0) {
            val last = list.optJSONObject(list.length() - 1)?.optString("url").orEmpty()
            if (last.isNotBlank()) return last
        }

        // Deterministic fallback: every YouTube video has a mq thumbnail.
        return "https://i.ytimg.com/vi/$id/mqdefault.jpg"
    }

    private companion object {
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 50
        const val WATCH_BASE = "https://www.youtube.com/watch?v="
        const val CACHE_TTL_MS = 5L * 60 * 1000
        const val CACHE_ENTRIES = 8
    }
}

/** Typed failures so the ViewModel can say something useful. */
sealed class SearchFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Network(cause: Throwable) :
        SearchFailure("Could not reach the service. Check the connection.", cause)

    class Extraction(cause: Throwable) : SearchFailure(
        cause.message
            ?.lineSequence()
            ?.map(String::trim)
            ?.lastOrNull { it.isNotEmpty() }
            ?.let { "Search failed: ${it.take(160)}" }
            ?: "The service did not answer in a shape we understand.",
        cause
    )
}

/** Human-readable text for a failed search. */
fun Throwable.toUserMessage(): String = when (this) {
    is SearchFailure -> message ?: "Search failed."
    is IOException -> "Network error. Check the connection and try again."
    else -> message ?: "Search failed."
}
