package com.killywilly.listen.download

import androidx.work.WorkInfo
import java.util.UUID

/** UI-facing projection of a [WorkInfo]. */
data class DownloadJob(
    val id: UUID,
    val state: WorkInfo.State,
    val progress: Int,
    val title: String,
    val error: String?,
    val savedPath: String?,
    val savedUri: String?,
    val attempt: Int
) {
    val isActive: Boolean
        get() = state == WorkInfo.State.ENQUEUED ||
            state == WorkInfo.State.RUNNING ||
            state == WorkInfo.State.BLOCKED
}

internal fun WorkInfo.toDownloadJob(): DownloadJob = DownloadJob(
    id = id,
    state = state,
    progress = progress.getInt(DownloadWorker.KEY_PROGRESS, 0).coerceIn(0, 100),
    title = progress.getString(DownloadWorker.KEY_TITLE)
        ?: outputData.getString(DownloadWorker.KEY_TITLE)
        ?: "Download",
    error = outputData.getString(DownloadWorker.KEY_ERROR),
    savedPath = outputData.getString(DownloadWorker.KEY_PATH),
    savedUri = outputData.getString(DownloadWorker.KEY_URI),
    attempt = runAttemptCount
)
