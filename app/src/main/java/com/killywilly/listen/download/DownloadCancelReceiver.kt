package com.killywilly.listen.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager
import java.util.UUID

/** Backs the "Cancel" action on the download notification. */
class DownloadCancelReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CANCEL) return
        val raw = intent.getStringExtra(EXTRA_WORK_ID) ?: return
        val id = runCatching { UUID.fromString(raw) }.getOrNull() ?: return
        WorkManager.getInstance(context).cancelWorkById(id)
    }

    companion object {
        const val ACTION_CANCEL = "com.killywilly.listen.action.CANCEL_DOWNLOAD"
        const val EXTRA_WORK_ID = "com.killywilly.listen.extra.WORK_ID"
    }
}
