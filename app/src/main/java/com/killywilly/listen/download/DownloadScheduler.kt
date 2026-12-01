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
 * Every download is a unique one-shot request tagged with [DownloadWorker.TAG_ALL].
 *
 * Unique work (not plain enqueue) so tapping the same result twice does not
 * produce two concurrent transfers writing into the same Music directory.
 */
object DownloadScheduler {

    private const val UNIQUE_PREFIX = "listen-download-"

    /**
     * [pageUrl] is the `StreamInfoItem.url()` from the search result. The worker
     * resolves it into a CDN audio URL itself, so the link never goes stale
     * between the tap and the network call.
     */
    fun enqueue(
        context: Context,
        pageUrl: String,
        title: String,
        artist: String
    ): UUID {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(
                workDataOf(
                    DownloadWorker.KEY_URL to pageUrl,
                    DownloadWorker.KEY_TITLE to title,
                    DownloadWorker.KEY_ARTIST to artist
                )
            )
            .addTag(DownloadWorker.TAG_ALL)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            // CDN tokens expire; a retry re-resolves instead of replaying a dead URL.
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
