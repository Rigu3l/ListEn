package com.killywilly.listen.search

/**
 * One row from a NewPipe search page, flattened to what the UI and the
 * downloader actually need.
 *
 * [url] is the canonical watch URL. It is the primary key for the row and the
 * exact value handed to the worker as input data.
 */
data class SearchResult(
    val id: String,
    val title: String,
    val uploader: String,
    val durationMs: Long,
    val thumbnailUrl: String?,
    val url: String
) {
    /** "3:41 · Uploader", skipping the dot when there is no uploader. */
    val subtitle: String
        get() = buildString {
            append(formatDuration(durationMs))
            if (uploader.isNotBlank()) {
                append("  ·  ")
                append(uploader)
            }
        }
}

internal fun formatDuration(millis: Long): String {
    if (millis <= 0L) return "--:--"
    val totalSeconds = millis / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
