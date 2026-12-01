package com.killywilly.listen.ui.player

import android.app.Application
import android.content.ComponentName
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.killywilly.listen.data.MusicRepository
import com.killywilly.listen.data.Song
import com.killywilly.listen.playback.PlaybackService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

/**
 * Owns the UI half of playback.
 *
 * The actual player lives in [PlaybackService]. This ViewModel holds a
 * [MediaController] — a thin binder proxy — so it can never leak an ExoPlayer
 * instance or keep audio alive after the UI is gone. Everything observable is
 * funnelled into one immutable [PlayerUiState].
 */
class PlayerViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = MusicRepository(application)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val controllerFuture: ListenableFuture<MediaController>
    private var controller: MediaController? = null

    /** Library snapshot the queue was built from. */
    private var library: List<Song> = emptyList()
    private val songsById = HashMap<String, Song>()

    /** Identity of the queue currently loaded in the service, so we only
     *  rebuild it when the underlying library actually changed. */
    private var loadedQueueSignature: String? = null

    private var ticker: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) startTicker() else stopTicker()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _uiState.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    isEnded = playbackState == Player.STATE_ENDED
                )
            }
            readPosition()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            _uiState.update { state ->
                state.copy(
                    currentSong = mediaItem?.mediaId?.let(songsById::get),
                    positionMs = 0L,
                    durationMs = 0L
                )
            }
            readPosition()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _uiState.update { it.copy(shuffle = shuffleModeEnabled) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _uiState.update { it.copy(repeatMode = repeatMode) }
        }
    }

    init {
        controllerFuture = MediaController.Builder(
            application,
            SessionToken(
                application,
                ComponentName(application, PlaybackService::class.java)
            )
        ).buildAsync()

        // Listener fires on the main thread once the session is bound.
        controllerFuture.addListener(
            {
                val bound = runCatching { controllerFuture.get() }.getOrNull()
                if (bound == null) {
                    _uiState.update { it.copy(bindFailed = true) }
                    return@addListener
                }
                controller = bound
                bound.addListener(listener)
                syncFromController()
                startTicker()
            },
            Executor { it.run() }
        )

        refreshLibrary()
    }

    // ------------------------------------------------------------------ library

    fun refreshLibrary() {
        viewModelScope.launch {
            val songs = runCatching { repository.loadSongs() }.getOrDefault(emptyList())
            library = songs
            songsById.clear()
            songs.forEach { songsById[it.id.toString()] = it }

            _uiState.update { state ->
                state.copy(
                    songs = songs,
                    isLoading = false,
                    currentSong = state.currentSong?.let { current ->
                        songsById[current.id.toString()] ?: current
                    }
                )
            }
        }
    }

    // ---------------------------------------------------------------- transport

    fun playSong(song: Song) {
        val bound = controller ?: return
        val items = library.map(Song::toMediaItem)
        if (items.isEmpty()) return

        val index = library.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        val signature = queueSignature()

        // Rebuild only when the queue actually changed. Otherwise just jump.
        if (signature != loadedQueueSignature) {
            bound.setMediaItems(items, index, 0L)
            loadedQueueSignature = signature
            bound.prepare()
        } else if (bound.currentMediaItemIndex != index) {
            bound.seekToDefaultPosition(index)
        }

        if (bound.playbackState == Player.STATE_IDLE) bound.prepare()
        bound.play()
    }

    fun togglePlayPause() {
        val bound = controller ?: return
        when {
            bound.isPlaying -> bound.pause()
            bound.playbackState == Player.STATE_IDLE -> {
                bound.prepare()
                bound.play()
            }
            else -> bound.play()
        }
    }

    fun next() {
        val bound = controller ?: return
        when {
            bound.hasNextMediaItem() -> bound.seekToNextMediaItem()
            // End of the queue: loop back to the top instead of doing nothing.
            bound.mediaItemCount > 0 -> {
                bound.seekToDefaultPosition(0)
                bound.play()
            }
        }
    }

    fun previous() {
        val bound = controller ?: return
        // Standard behaviour: restart the track if we are past the 3s mark.
        if (bound.currentPosition > RESTART_THRESHOLD_MS) {
            bound.seekTo(0L)
        } else if (bound.hasPreviousMediaItem()) {
            bound.seekToPreviousMediaItem()
        } else {
            bound.seekTo(0L)
        }
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0L))
        _uiState.update { it.copy(positionMs = positionMs.coerceAtLeast(0L)) }
    }

    fun toggleShuffle() {
        val bound = controller ?: return
        bound.shuffleModeEnabled = !bound.shuffleModeEnabled
    }

    fun cycleRepeat() {
        val bound = controller ?: return
        bound.repeatMode = when (bound.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun stop() {
        controller?.stop()
    }

    // ------------------------------------------------------------------ plumbing

    private fun syncFromController() {
        val bound = controller ?: return
        _uiState.update {
            it.copy(
                currentSong = bound.currentMediaItem?.mediaId?.let(songsById::get),
                isPlaying = bound.isPlaying,
                isBuffering = bound.playbackState == Player.STATE_BUFFERING,
                shuffle = bound.shuffleModeEnabled,
                repeatMode = bound.repeatMode,
                hasQueue = bound.mediaItemCount > 0
            )
        }
        readPosition()
    }

    private fun readPosition() {
        val bound = controller ?: return
        val duration = bound.duration.takeIf { it > 0L } ?: 0L
        _uiState.update {
            it.copy(
                positionMs = bound.currentPosition.coerceAtLeast(0L),
                durationMs = duration
            )
        }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = viewModelScope.launch {
            while (isActive) {
                readPosition()
                delay(PROGRESS_TICK_MS)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    private fun queueSignature(): String =
        library.joinToString(separator = "|", limit = 512) { it.id.toString() }

    override fun onCleared() {
        stopTicker()
        controller?.removeListener(listener)
        controller = null
        // Releases the binder, not the player. The service keeps playing.
        MediaController.releaseFuture(controllerFuture)
        super.onCleared()
    }

    private companion object {
        const val PROGRESS_TICK_MS = 500L
        const val RESTART_THRESHOLD_MS = 3_000L
    }
}

/** Everything the player UI reads. One object, no scattered flows. */
data class PlayerUiState(
    val songs: List<Song> = emptyList(),
    val currentSong: Song? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isEnded: Boolean = false,
    val isLoading: Boolean = true,
    val bindFailed: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val hasQueue: Boolean = false
) {
    val progressFraction: Float
        get() = if (durationMs <= 0L) 0f
        else (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
}

/** MediaStore row -> MediaItem. Artwork URI rides along so the notification and
 *  the lock screen pick up album art without extra work. */
fun Song.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id.toString())
    .setUri(uri)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setArtworkUri(albumArtUri)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build()
    )
    .build()
