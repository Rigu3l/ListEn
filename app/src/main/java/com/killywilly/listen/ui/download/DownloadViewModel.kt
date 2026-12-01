package com.killywilly.listen.ui.download

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.killywilly.listen.download.DownloadJob
import com.killywilly.listen.download.DownloadScheduler
import com.killywilly.listen.download.DownloadWorker
import com.killywilly.listen.download.toDownloadJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Download tab state.
 *
 * WorkManager is the source of truth: the job list is derived straight from
 * [WorkManager.getWorkInfosByTagFlow], so the UI survives process death and
 * never drifts from what the worker is actually doing.
 */
class DownloadViewModel(application: Application) : AndroidViewModel(application) {

    private val workManager = WorkManager.getInstance(application)

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    val jobs: StateFlow<List<DownloadJob>> = workManager
        .getWorkInfosByTagFlow(DownloadWorker.TAG_ALL)
        .map { infos ->
            infos.asSequence()
                .map(WorkInfo::toDownloadJob)
                .sortedWith(compareByDescending<DownloadJob> { it.isActive })
                .toList()
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    val canSubmit: StateFlow<Boolean> = _urlInput
        .map { value ->
            val trimmed = value.trim()
            trimmed.startsWith("http://") || trimmed.startsWith("https://")
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun onUrlChanged(value: String) {
        _urlInput.value = value
        if (_message.value != null) _message.value = null
    }

    fun submit() {
        val url = _urlInput.value.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            _message.value = "Paste a link first."
            return
        }
        DownloadScheduler.enqueue(getApplication(), url)
        _urlInput.value = ""
        _message.value = "Queued."
    }

    fun cancel(id: UUID) = DownloadScheduler.cancel(getApplication(), id)

    fun cancelAll() = DownloadScheduler.cancelAll(getApplication())

    fun dismissMessage() {
        _message.value = null
    }
}
