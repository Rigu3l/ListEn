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

/** Extensions and MIME types the downloader can produce, in one place so the
 *  sink and the scanner agree on what counts as audio. */
object AudioFormats {

    val MIME_BY_EXTENSION = mapOf(
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "opus" to "audio/opus",
        "ogg" to "audio/ogg",
        "wav" to "audio/wav",
        "flac" to "audio/flac",
        "webm" to "audio/webm"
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

    /** MediaStore column used to filter the library query. */
    const val MIME_COLUMN = MediaStore.Audio.Media.MIME_TYPE

    fun mimeFor(extension: String): String =
        MIME_BY_EXTENSION[extension.lowercase()] ?: "audio/mpeg"

    fun isAudioMime(mime: String?): Boolean =
        mime != null && mime in SCANNABLE_MIME_TYPES

    /**
     * Content-Type from a CDN is rarely clean ("audio/mp4; codecs=mp4a.40.2").
     * Strip parameters, then map to a container extension the player can open.
     * Unknown types fall back to m4a, which is what YouTube serves by default.
     */
    fun extensionFor(contentType: String?): String {
        val bare = contentType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
            ?: return DEFAULT_EXTENSION

        return when (bare) {
            "audio/mp4", "audio/x-m4a", "audio/m4a", "video/mp4" -> "m4a"
            "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mpeg" -> "mp3"
            "audio/webm", "video/webm" -> "webm"
            "audio/ogg" -> "ogg"
            "audio/opus" -> "opus"
            "audio/aac", "audio/aacp" -> "aac"
            "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
            "audio/flac", "audio/x-flac" -> "flac"
            else -> DEFAULT_EXTENSION
        }
    }

    /** Inverse of [extensionFor] for callers that already know the container. */
    fun mimeForContentType(contentType: String?): String = mimeFor(extensionFor(contentType))

    private const val DEFAULT_EXTENSION = "m4a"
}
