package com.killywilly.listen.data

import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri

/**
 * One playable row out of MediaStore.
 *
 * [uri] is the canonical content:// stream the player hands to ExoPlayer.
 * [albumArtUri] is derived, never stored: MediaStore exposes album art under a
 * synthetic collection keyed by album id.
 */
data class Song(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val mimeType: String,
    val dateAdded: Long
) {
    val albumArtUri: Uri
        get() = "$ALBUM_ART_BASE$albumId".toUri()

    companion object {
        // Still the only portable album-art endpoint across OEM MediaStore impls.
        private const val ALBUM_ART_BASE = "content://media/external/audio/albumart/"
    }
}

/** Extensions the downloader can produce. Kept in one place so the sink and
 *  the scanner agree on what counts as audio. */
object AudioFormats {
    val MIME_BY_EXTENSION = mapOf(
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "opus" to "audio/opus",
        "ogg" to "audio/ogg",
        "wav" to "audio/wav",
        "flac" to "audio/flac"
    )

    val EXTENSIONS: Set<String> = MIME_BY_EXTENSION.keys

    /** MediaStore reports m4a as either of these depending on the OEM. */
    val SCANNABLE_MIME_TYPES: Set<String> = buildSet {
        addAll(MIME_BY_EXTENSION.values)
        add("audio/x-m4a")
        add("audio/mp4a-latm")
        add("audio/mpeg3")
        add("audio/x-mpeg")
    }

    fun mimeFor(extension: String): String =
        MIME_BY_EXTENSION[extension.lowercase()] ?: "audio/mpeg"

    fun isAudioMime(mime: String?): Boolean =
        mime != null && mime in SCANNABLE_MIME_TYPES

    /** MediaStore column used to filter the library query. */
    const val MIME_COLUMN = MediaStore.Audio.Media.MIME_TYPE
}
