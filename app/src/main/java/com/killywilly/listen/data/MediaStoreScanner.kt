package com.killywilly.listen.data

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads the device audio library out of MediaStore.
 *
 * Selection is deliberately narrow: only rows the platform already considers
 * music, with a sane duration, and only containers the player can decode. That
 * keeps ringtones, notification blips and voice memos out of the list without
 * a second pass in Kotlin.
 */
class MediaStoreScanner(private val context: Context) {

    private val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.ALBUM_ID,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.MIME_TYPE,
        MediaStore.Audio.Media.DATE_ADDED
    )

    suspend fun scan(): List<Song> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val selection = buildString {
            append(MediaStore.Audio.Media.IS_MUSIC).append(" != 0")
            append(" AND ").append(MediaStore.Audio.Media.DURATION).append(" > 1000")
        }
        // Newest first so a fresh download lands at the top of the list.
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        val out = ArrayList<Song>(256)
        runCatching {
            context.contentResolver.query(
                collection, projection, selection, null, sortOrder
            )?.use { cursor -> readCursor(cursor, out) }
        }
        out
    }

    private fun readCursor(cursor: Cursor, out: MutableList<Song>) {
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
        val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
        val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
        val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
        val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
        val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
        val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)

        // A malformed cursor is a refused read, not a partial list.
        while (cursor.moveToNext()) {
            val mime = cursor.getString(mimeCol)
            if (!AudioFormats.isAudioMime(mime)) continue

            val id = cursor.getLong(idCol)
            if (id <= 0L) continue

            out += Song(
                id = id,
                uri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id
                ),
                title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() }
                    ?: UNKNOWN_TITLE,
                artist = cursor.getString(artistCol)?.takeIf {
                    it.isNotBlank() && it != MediaStore.UNKNOWN_STRING
                } ?: UNKNOWN_ARTIST,
                album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() }
                    ?: UNKNOWN_ALBUM,
                albumId = cursor.getLong(albumIdCol),
                durationMs = cursor.getLong(durationCol).coerceAtLeast(0L),
                mimeType = mime.orEmpty(),
                dateAdded = cursor.getLong(addedCol)
            )
        }
    }

    private companion object {
        const val UNKNOWN_TITLE = "Untitled"
        const val UNKNOWN_ARTIST = "Unknown artist"
        const val UNKNOWN_ALBUM = "Unknown album"
    }
}
