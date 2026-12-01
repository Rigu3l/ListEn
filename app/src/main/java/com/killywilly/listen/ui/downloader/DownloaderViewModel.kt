package com.killywilly.listen.ui.downloader

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.killywilly.listen.download.DownloadEngine
import com.killywilly.listen.download.DownloadJob
import com.killywilly.listen.download.DownloadScheduler
import com.killywilly.listen.download.DownloadWorker
import com.killywilly.listen.download.toDownloadJob
import com.killywilly.listen.search.SearchRepository
import com.killywilly.listen.search.SearchResult
import com.killywilly.listen.search.toUserMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

/** Everything the downloader tab can be showing. */
sealed interface SearchUiState {
    data object Idle : SearchUiState

    /** First run only: the bundled engine is unpacking. */
    data object Preparing : SearchUiState
    data object Loading : SearchUiState
    data class Success(val results: List<SearchResult>) : SearchUiState
    data class Error(val message: String) : SearchUiState
}

/**
 * Search + queue state for the downloader tab.
 *
 * Search results live here; the download queue does not. WorkManager owns that,
 * so the job list is derived from `getWorkInfosByTagFlow` and survives process
 * death without any persistence code on our side.
 */
class DownloaderViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = SearchRepository(application)
    private val workManager = WorkManager.getInstance(application)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _searchState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

    // One-shot snackbar lines. extraBufferCapacity so tryEmit never drops a tap.
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var searchJob: Job? = null

    val jobs: StateFlow<List<DownloadJob>> = workManager
        .getWorkInfosByTagFlow(DownloadWorker.TAG_ALL)
        .map { infos ->
            // Only live work. Finished and failed jobs leave the strip as soon
            // as they settle — the downloader tab is a queue, not a history.
            infos.asSequence()
                .map(WorkInfo::toDownloadJob)
                .filter { it.isActive }
                .sortedByDescending { it.progress }
                .toList()
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    init {
        // A failed job vanishes from the queue, so without this the row is the
        // only place its error ever appeared — for a few milliseconds. Report
        // each failure once, by work id.
        viewModelScope.launch {
            val reported = mutableSetOf<UUID>()
            workManager.getWorkInfosByTagFlow(DownloadWorker.TAG_ALL).collect { infos ->
                for (info in infos) {
                    if (info.state != WorkInfo.State.FAILED) continue
                    if (!reported.add(info.id)) continue
                    val job = info.toDownloadJob()
                    val detail = job.error?.takeIf { it.isNotBlank() } ?: "Unknown error."
                    _messages.tryEmit("Download failed: ${job.title} — $detail")
                }
            }
        }
    }

    fun onQueryChange(value: String) {
        _query.value = value
        // Clearing the field resets the pane instead of leaving stale rows.
        if (value.isBlank() && _searchState.value is SearchUiState.Error) {
            _searchState.value = SearchUiState.Idle
        }
    }

    fun search() {
        val trimmed = _query.value.trim()
        if (trimmed.isEmpty()) {
            _searchState.value = SearchUiState.Idle
            return
        }

        // A second tap cancels the in-flight query rather than racing it.
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            // First run pays the ~40 MB engine unpack. Name it, so a long wait
            // reads as "setting up" instead of "broken". Application.onCreate
            // already started this, so it is usually finished before we get here.
            if (!DownloadEngine.isReady()) {
                _searchState.value = SearchUiState.Preparing
                runCatching { DownloadEngine.ensure(getApplication()) }
            }

            _searchState.value = SearchUiState.Loading
            repository.search(trimmed).fold(
                onSuccess = { results ->
                    _searchState.value = SearchUiState.Success(results)
                },
                onFailure = { failure ->
                    _searchState.value = SearchUiState.Error(failure.toUserMessage())
                }
            )
        }
    }

    fun download(result: SearchResult) {
        DownloadScheduler.enqueue(
            context = getApplication(),
            pageUrl = result.url,
            title = result.title,
            artist = result.uploader
        )
        _messages.tryEmit("Download started for ${result.title}")
    }

    fun cancel(id: UUID) {
        DownloadScheduler.cancel(getApplication(), id)
    }

    fun cancelAll() {
        DownloadScheduler.cancelAll(getApplication())
    }
}
