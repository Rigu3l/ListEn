package com.killywilly.listen.search

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchExtractor
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException

/** A direct, downloadable audio URL plus the metadata that travels with it. */
data class ResolvedAudio(
    val url: String,
    val title: String,
    val artist: String,
    val extension: String
)

/**
 * NewPipe Extractor, wrapped for two jobs: search a catalogue, and turn a
 * watch-page URL into a direct audio stream URL.
 *
 * Every call runs on [Dispatchers.IO] — extraction is network-bound and does
 * its own regex/DOM work. Failures come back as `Result.failure` so callers map
 * them to a UI state without a try/catch in the composable layer.
 */
class SearchRepository(context: Context) {

    private val appContext = context.applicationContext

    // ------------------------------------------------------------------ search

    suspend fun search(query: String, limit: Int = DEFAULT_LIMIT): Result<List<SearchResult>> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return@withContext Result.success(emptyList())
            }

            try {
                NewPipeBootstrap.ensure(appContext)

                val extractor = ServiceList.YouTube.getSearchExtractor(trimmed)
                val page = extractor.initialPage

                val results = page.items
                    .asSequence()
                    .filterIsInstance<StreamInfoItem>()
                    .filter { it.url.startsWith("http") }
                    .take(limit)
                    .map(::toSearchResult)
                    .toList()

                Result.success(results)
            } catch (nothingFound: SearchExtractor.NothingFoundException) {
                // A miss is not an error. Empty list drives the empty state.
                Result.success(emptyList())
            } catch (io: IOException) {
                Result.failure(SearchFailure.Network(io))
            } catch (t: Throwable) {
                Result.failure(SearchFailure.Extraction(t))
            }
        }

    // ---------------------------------------------------------------- stream URL

    /**
     * Resolve a watch page into a direct CDN audio URL.
     *
     * Preference order is m4a first — it is the container every OEM MediaStore
     * and every ExoPlayer build decodes without argument — then highest average
     * bitrate. DASH audio is fine here: for YouTube the DASH audio stream is a
     * single complete file behind one videoplayback URL, not separate segments,
     * so a plain GET returns the whole track.
     */
    suspend fun resolveAudioStream(pageUrl: String): Result<ResolvedAudio> =
        withContext(Dispatchers.IO) {
            try {
                NewPipeBootstrap.ensure(appContext)

                val info = StreamInfo.getInfo(ServiceList.YouTube, pageUrl)

                val stream = info.audioStreams
                    .asSequence()
                    .filter { it.url?.isNotBlank() == true }
                    .sortedWith(
                        compareByDescending<AudioStream> { it.isM4a() }
                            .thenByDescending { it.averageBitrate }
                    )
                    .firstOrNull()
                    ?: return@withContext Result.failure(
                        SearchFailure.Extraction(
                            IllegalStateException("No audio stream came back for that track.")
                        )
                    )

                val directUrl = stream.url?.takeIf { it.isNotBlank() }
                    ?: return@withContext Result.failure(
                        SearchFailure.Extraction(
                            IllegalStateException("The audio stream carried no URL.")
                        )
                    )

                Result.success(
                    ResolvedAudio(
                        url = directUrl,
                        title = info.name.orEmpty(),
                        artist = info.uploaderName.orEmpty(),
                        extension = stream.format?.suffix?.takeIf { it.isNotBlank() } ?: "m4a"
                    )
                )
            } catch (io: IOException) {
                Result.failure(SearchFailure.Network(io))
            } catch (t: Throwable) {
                Result.failure(SearchFailure.Extraction(t))
            }
        }

    private fun AudioStream.isM4a(): Boolean =
        format?.mimeType?.startsWith("audio/mp4") == true

    private fun toSearchResult(item: StreamInfoItem): SearchResult = SearchResult(
        id = item.url,
        title = item.name.takeIf { it.isNotBlank() } ?: "Untitled",
        uploader = item.uploaderName.orEmpty(),
        // NewPipe reports stream duration in whole seconds.
        durationMs = item.duration.coerceAtLeast(0L) * 1000L,
        thumbnailUrl = item.thumbnails.firstOrNull()?.url,
        url = item.url
    )

    private companion object {
        const val DEFAULT_LIMIT = 20
    }
}

/** Typed failures so the ViewModel can say something useful. */
sealed class SearchFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Network(cause: Throwable) :
        SearchFailure("Could not reach the service. Check the connection.", cause)

    class Extraction(cause: Throwable) :
        SearchFailure("The service did not answer in a shape we understand.", cause)
}

/** Human-readable text for a failed search or a failed resolve. */
fun Throwable.toUserMessage(): String = when (this) {
    is SearchFailure -> message ?: "Search failed."
    is IOException -> "Network error. Check the connection and try again."
    else -> message ?: "Search failed."
}
