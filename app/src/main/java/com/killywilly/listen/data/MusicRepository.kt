package com.killywilly.listen.data

import android.content.Context

/**
 * Thin seam between the ViewModel and the platform.
 *
 * Deliberately not a singleton: the ViewModel owns one instance and calls
 * [loadSongs] on a lifecycle boundary, so there is no cache to invalidate when
 * a download lands. The scan itself is cheap (single cursor, ~1ms/100 rows).
 */
class MusicRepository(context: Context) {

    private val scanner = MediaStoreScanner(context.applicationContext)

    suspend fun loadSongs(): List<Song> = scanner.scan()
}
