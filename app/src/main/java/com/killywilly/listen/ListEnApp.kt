package com.killywilly.listen

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class ListEnApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createDownloadChannel()
    }

    /**
     * Channel must exist before the worker calls startForeground(). Creating it
     * here means the very first download never races the notification manager.
     */
    private fun createDownloadChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            DOWNLOAD_CHANNEL_ID,
            getString(R.string.download_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.download_channel_description)
            setShowBadge(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val DOWNLOAD_CHANNEL_ID = "listen_downloads"
    }
}
