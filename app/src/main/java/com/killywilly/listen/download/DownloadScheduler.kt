package com.killywilly.listen.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Every download is a unique one-shot work request tagged with [DownloadWorker.TAG_ALL].
 *
 * Unique work (not plain enqueue) so the same URL tapped twice does not produce
 * two concurrent yt-dlp processes fighting over the same cache dir.
 */
object DownloadScheduler {

    private const val UNIQUE_PREFIX = "listen-download-"

    fun enqueue(context: Context, url: String): UUID {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_URL to url))
            .addTag(DownloadWorker.TAG_ALL)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            // Extraction is the flaky step (rate limits, transient 403s), so give
            // it real backoff instead of a single shot.
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_PREFIX + request.id,
            ExistingWorkPolicy.KEEP,
            request
        )
        return request.id
    }

    fun cancel(context: Context, id: UUID) {
        WorkManager.getInstance(context).cancelWorkById(id)
    }

    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag(DownloadWorker.TAG_ALL)
    }
}
